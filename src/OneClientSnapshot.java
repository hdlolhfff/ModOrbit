import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

// Never ask SQLite to open the live WAL, take locks, recover, or create launcher sidecars.
final class OneClientSnapshot {
    private static final int LIMIT=128*1024*1024;
    private record State(PinnedDirectory.Stamp directory,PinnedDirectory.Stamp db,
        PinnedDirectory.Stamp wal,PinnedDirectory.Stamp journal,PinnedDirectory.Stamp shm){}
    interface Query<T> { T read(byte[] image)throws IOException; }
    interface Guard { void check()throws IOException; }

    private static State state(PinnedDirectory dir,String name)throws IOException{
        var s=new State(dir.current(),dir.find(name),dir.find(name+"-wal"),
            dir.find(name+"-journal"),dir.find(name+"-shm"));
        for(var file:new PinnedDirectory.Stamp[]{s.db,s.wal,s.journal,s.shm})
            if(file!=null&&(!file.regular()||file.links()!=1))
                throw new IOException("Unsafe OneClient database or sidecar");
        if(s.db==null||s.db.size()==0||s.journal!=null&&s.journal.size()>0)
            throw new IOException("Missing database or pending rollback journal");
        if(!s.directory.equals(dir.current()))throw changed();
        return s;
    }

    static boolean launcher(String command){
        String name=command.replace('\\','/').toLowerCase(Locale.ROOT);
        return name.contains("/oneclient.app/")||name.contains("/onelauncher.app/")||
            name.substring(name.lastIndexOf('/')+1).matches("one[ -]?(client|launcher)([.]exe)?");
    }

    static void requireClosed()throws IOException{
        try(var processes=ProcessHandle.allProcesses()){
            String user=ProcessHandle.current().info().user().orElseThrow();
            for(var process:processes.toList()){
                var info=process.info();
                if(info.command().map(OneClientSnapshot::launcher).orElse(false))
                    throw new IOException("Quit OneClient for this operation. Mod installs and FPS transfers only require Minecraft to be closed.");
                if(info.command().isEmpty()&&process.isAlive()&&user.equals(info.user().orElse(File.separatorChar==92?"":user)))
                    throw new IOException("Cannot establish launcher process identity");
            }
        }catch(RuntimeException ex){throw new IOException("Cannot verify OneClient process state",ex);}
    }

    static final class Changed extends IOException {
        Changed(){super("OneClient database changed during discovery. Refresh after activity settles.");}
    }
    private static Changed changed(){return new Changed();}

    private static byte[] wal(PinnedDirectory dir,String name,State s)throws IOException{
        return s.wal==null?new byte[0]:dir.read(name+"-wal",s.wal,LIMIT);
    }
    private static void confirm(PinnedDirectory dir,String name,State before,byte[] base,byte[] log)throws IOException{
        if(!before.equals(state(dir,name))||!Arrays.equals(base,dir.read(name,before.db,LIMIT))||
           !Arrays.equals(log,wal(dir,name,before))||!before.equals(state(dir,name)))throw changed();
    }

    // SQLite WAL-index format, https://sqlite.org/walformat.html#walidxfmt
    // Only the first 100 bytes describe the published commit and checkpoint.
    // Reader marks and lock bytes can change without changing that commit.
    private record Index(byte[] header,int frames,int pages,int pageSize,int bigEndian,
                         int checksumA,int checksumB,long salts) {}
    private static IOException indexError(String detail){
        return new IOException("OneClient WAL index: "+detail);
    }
    private static Index index(PinnedDirectory dir,String name,State state)throws IOException{
        if(state.shm==null)return null;
        if(state.shm.size()<136)throw indexError("shared header is incomplete");
        byte[] data=dir.read(name+"-shm",state.shm,8*1024*1024);
        if(!Arrays.equals(data,0,48,data,48,96))throw indexError("the two commit headers disagree");
        var h=ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
        if(h.getInt(0)!=3007000||h.get(12)!=1)throw indexError("header not initialized or unsupported");
        var check=new Checksum();
        check.add(h,0,40);
        if(check.a!=h.getInt(40)||check.b!=h.getInt(44))throw indexError("header checksum mismatch");
        int frames=h.getInt(16),pages=h.getInt(20),backfill=h.getInt(96);
        if(frames<0||pages<0||backfill<0||backfill>frames)throw indexError("inconsistent checkpoint");
        int page=Short.toUnsignedInt(h.getShort(14));
        // Salt bytes are copied verbatim from the big-endian WAL header.
        return new Index(Arrays.copyOf(data,100),frames,pages,page==1?65536:page,h.get(13),
            h.getInt(24),h.getInt(28),ByteBuffer.wrap(data).getLong(32));
    }
    private static void confirmIndex(PinnedDirectory dir,String name,State state,Index first)throws IOException{
        if(first!=null&&!Arrays.equals(first.header,index(dir,name,state).header))throw changed();
    }
    // Used by all OneClient-open reads. Do not ask SQLite to touch the live files.
    static <T> T current(Path db,Guard guard,Query<T> query)throws IOException{
        return query(db,guard,query,true);
    }
    // Both clean and WAL inputs must be quiescent. SQLite receives only a private memory image.
    static <T> T query(Path db,Guard guard,Query<T> query)throws IOException{
        return query(db,guard,query,false);
    }
    private static <T> T query(Path db,Guard guard,Query<T> query,boolean useIndex)throws IOException{
        guard.check();
        String name=db.getFileName().toString();
        try(var dir=new PinnedDirectory(db.getParent())){
            State before=state(dir,name);
            Index published=useIndex?index(dir,name,before):null;
            byte[] base=dir.read(name,before.db,LIMIT),log=null,image=null;
            try{
                log=wal(dir,name,before);
                confirm(dir,name,before,base,log);
                confirmIndex(dir,name,before,published);
                if(published!=null&&published.frames==0){
                    // An empty index can coexist with a preallocated WAL after restart.
                    // Only a complete main file may supply this snapshot.
                    if(base.length<100)throw indexError("short main database");
                    int page=Short.toUnsignedInt(ByteBuffer.wrap(base).getShort(16));
                    if(page==1)page=65536;
                    if(page<512||Integer.bitCount(page)!=1||base.length%page!=0||
                       published.pages!=0&&published.pages!=base.length/page)
                        throw indexError("empty index disagrees with main database size");
                    image=base.clone();
                }else if(published==null&&log.length==0)image=base.clone();
                else image=materialize(base,log,published);
                guard.check();
                T result=query.read(image);
                confirm(dir,name,before,base,log);
                confirmIndex(dir,name,before,published);
                guard.check();
                if(!before.equals(state(dir,name)))throw changed();
                return result;
            }finally{
                if(image!=null)Arrays.fill(image,(byte)0);
                Arrays.fill(base,(byte)0);
                if(log!=null)Arrays.fill(log,(byte)0);
            }
        }
    }

    private static IOException invalid(){return new IOException("Invalid or incomplete OneClient WAL. Retry after launcher activity settles.");}

    // SQLite stores checksum fields big-endian. The magic selects the word order of the input.
    private static final class Checksum {
        int a,b;
        // Bulk-decode each page once. In interpreted mode, a getInt call per
        // word can keep a live WAL snapshot open across several commits.
        private int[] buffer;
        void add(ByteBuffer words,int start,int length){
            if(length<=40){
                for(int i=start;i<start+length;i+=8){
                    a+=words.getInt(i)+b;
                    b+=words.getInt(i+4)+a;
                }
                return;
            }
            int count=length/4;
            if(buffer==null||buffer.length<count)buffer=new int[count];
            words.position(start).asIntBuffer().get(buffer,0,count);
            int x=a,y=b;
            for(int i=0;i<count;i+=2){
                x+=buffer[i]+y;
                y+=buffer[i+1]+x;
            }
            a=x;b=y;
        }
        void verify(ByteBuffer fields,int offset)throws IOException{
            if(a!=fields.getInt(offset)||b!=fields.getInt(offset+4))throw invalid();
        }
    }

    // Validate the entire generation before applying only frames through its last commit.
    // A reset can leave an older generation cut off at SQLite's journal size limit.
    private static byte[] materialize(byte[] base,byte[] log,Index published)throws IOException{
        ByteBuffer db=ByteBuffer.wrap(base),wal=ByteBuffer.wrap(log);
        if(base.length<100||log.length<32||db.getLong(0)!=0x53514c6974652066L||
            db.getLong(8)!=0x6f726d6174203300L||db.getShort(18)!=0x0202||
            (wal.getInt(0)&~1)!=0x377f0682||wal.getInt(4)!=3007000)throw invalid();
        int page=wal.getInt(8);
        if(page<512||page>65536||Integer.bitCount(page)!=1||
            Short.toUnsignedInt(db.getShort(16))!=(page==65536?1:page)||
            base.length%page!=0)throw invalid();
        ByteBuffer words=wal.duplicate().order((wal.getInt(0)&1)==0?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
        Checksum sum=new Checksum();
        sum.add(words,0,24);
        sum.verify(wal,24);
        int end=log.length;
        if(published!=null){
            if(published.pageSize!=page||published.bigEndian!=(wal.getInt(0)&1)||
               published.salts!=wal.getLong(16))throw indexError("generation or page size mismatch");
            long committedEnd=32L+(page+24L)*published.frames;
            if(committedEnd>log.length)throw indexError("committed frame missing from WAL");
            end=(int)committedEnd;
        }
        int last=0,pages=0;
        for(int pos=32;pos<end;pos+=page+24){
            // Even a partial old frame must carry both salts. An unidentified
            // fragment or a truncated current-generation frame remains fatal.
            if(log.length-pos<16)throw invalid();
            int number=wal.getInt(pos),size=wal.getInt(pos+4);
            if(wal.getLong(pos+8)!=wal.getLong(16)){
                if(published!=null)throw indexError("generation changed inside committed frames");
                // Only a contiguous, recognizably older suffix is ignored. Never skip a
                // damaged current-generation frame and resume applying later commits.
                if(last==0||wal.getInt(pos+8)!=wal.getInt(16)-1||wal.getInt(pos+12)==wal.getInt(20))throw invalid();
                long prior=wal.getLong(pos+8);
                for(int tail=pos;tail<log.length;tail+=page+24)
                    if(log.length-tail<16||wal.getLong(tail+8)!=prior)throw invalid();
                break;
            }
            if(log.length-pos<page+24||number<=0||number>LIMIT/page||size<0||size>LIMIT/page)throw invalid();
            sum.add(words,pos,8);
            sum.add(words,pos+24,page);
            if(published!=null&&(sum.a!=wal.getInt(pos+16)||sum.b!=wal.getInt(pos+20)))
                throw indexError("checksum mismatch at committed frame "+(1+(pos-32)/(page+24)));
            sum.verify(wal,pos+16);
            if(size!=0){last=pos;pages=size;}
        }
        if(published!=null&&(last!=end-page-24||pages!=published.pages||
           sum.a!=published.checksumA||sum.b!=published.checksumB))
            throw indexError("last commit does not match the published index");
        if(last==0)throw invalid();
        byte[] image=Arrays.copyOf(base,pages*page);
        BitSet covered=new BitSet(pages);
        covered.set(0,Math.min(pages,base.length/page));
        for(int pos=32;pos<=last;pos+=page+24){
            int number=wal.getInt(pos);
            if(number>pages)continue;
            System.arraycopy(log,pos+24,image,(number-1)*page,page);
            covered.set(number-1);
        }
        if(covered.cardinality()!=pages)throw invalid();
        return image;
    }
}
