import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static java.lang.foreign.ValueLayout.*;


// Darwin arm64 only. Do not substitute pathname operations when these facilities are absent.
// Native file identities use the LP64 struct stat from the macOS SDK (sys/stat.h).
final class PinnedDirectory implements AutoCloseable {
    record Id(int device,long inode,long birth,long nanos){}
    record Stamp(Id id,int type,long size,long change,long nanos,int links){
        boolean regular(){return type==0100000;}
        boolean link(){return type==0120000;}
    }
    interface Check { void run()throws IOException; }
    private static final int DIRECTORY=0x100000, SAFE=0x21000004; // CLOEXEC | NOFOLLOW_ANY | NONBLOCK
    private final int fd;
    final Path path;
    final Id id;
    private boolean closed;

    private static class Lib {
        static final Linker LINK=Linker.nativeLinker();
        static final SymbolLookup SYSTEM=SymbolLookup.libraryLookup("/usr/lib/libSystem.B.dylib",Arena.global());
        static MethodHandle fn(String name,MemoryLayout result,MemoryLayout... args){
            return LINK.downcallHandle(SYSTEM.findOrThrow(name),FunctionDescriptor.of(result,args));
        }
        static final MethodHandle OPEN=LINK.downcallHandle(SYSTEM.findOrThrow("openat"),
            FunctionDescriptor.of(JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT),Linker.Option.firstVariadicArg(3));
        static final MethodHandle LIST=fn("fdopendir",ADDRESS,JAVA_INT);
        static final MethodHandle NEXT=fn("readdir_r",JAVA_INT,ADDRESS,ADDRESS,ADDRESS);
        static final MethodHandle FINISH=fn("closedir",JAVA_INT,ADDRESS);
        static final MethodHandle CLOSE=fn("close",JAVA_INT,JAVA_INT);
        static final MethodHandle STAT=fn("fstat",JAVA_INT,JAVA_INT,ADDRESS);
        static final MethodHandle AT=LINK.downcallHandle(SYSTEM.findOrThrow("fstatat"),
            FunctionDescriptor.of(JAVA_INT,JAVA_INT,ADDRESS,ADDRESS,JAVA_INT),Linker.Option.captureCallState("errno"));
        static final StructLayout ERR=Linker.Option.captureStateLayout();
        static final long OFFSET=ERR.byteOffset(MemoryLayout.PathElement.groupElement("errno"));
        static final MethodHandle LINKTEXT=fn("readlinkat",JAVA_LONG,JAVA_INT,ADDRESS,ADDRESS,JAVA_LONG);
        static final MethodHandle READ=fn("pread",JAVA_LONG,JAVA_INT,ADDRESS,JAVA_LONG,JAVA_LONG);
        static final MethodHandle WRITE=fn("pwrite",JAVA_LONG,JAVA_INT,ADDRESS,JAVA_LONG,JAVA_LONG);
        static final MethodHandle TEMP=fn("tmpfile",ADDRESS);
        static final MethodHandle NUMBER=fn("fileno",JAVA_INT,ADDRESS);
        static final MethodHandle END=fn("fclose",JAVA_INT,ADDRESS);
        static final MethodHandle CLONE=fn("fclonefileat",JAVA_INT,JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT);
    }

    static void supported()throws IOException{
        if(!System.getProperty("os.name").startsWith("Mac")||!"aarch64".equals(System.getProperty("os.arch"))||
           ADDRESS.byteSize()!=8||ByteOrder.nativeOrder()!=ByteOrder.LITTLE_ENDIAN)
            throw new IOException("Secure file operations require Apple Silicon macOS");
        try{Objects.requireNonNull(Lib.CLONE);}
        catch(LinkageError|RuntimeException e){throw new IOException("Secure Darwin operations unavailable",e);}
    }

    private static long call(MethodHandle h,Object... args)throws IOException{
        try{return ((Number)h.invokeWithArguments(args)).longValue();}
        catch(Throwable ex){throw new IOException("Descriptor operation failed",ex);}
    }
    private static void release(int fd)throws IOException{
        if(call(Lib.CLOSE,fd)!=0)throw new IOException("Cannot close descriptor");
    }
    private static String leaf(String name)throws IOException{
        if(name.isEmpty()||name.equals(".")||name.equals("..")||name.indexOf('/')>=0||name.indexOf(0)>=0||
           !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(name))
            throw new IOException("Invalid directory entry");
        return name;
    }
    private static int open(int parent,String name,int flags)throws IOException{
        try(Arena a=Arena.ofConfined()){
            int n=(int)call(Lib.OPEN,parent,a.allocateFrom(name),SAFE|flags);
            if(n<0)throw new IOException("Cannot securely open "+name);
            return n;
        }
    }
    private static int walk(Path path)throws IOException{
        // Darwin checks every component in one lookup. Ancestors need search access
        // only. Never retry with weaker flags if the operation is unavailable.
        return open(-2,path.toString(),DIRECTORY);
    }

    private static Stamp decode(MemorySegment b)throws IOException{
        Id id=new Id(b.get(JAVA_INT,0),b.get(JAVA_LONG,8),b.get(JAVA_LONG,80),b.get(JAVA_LONG,88));
        if(id.inode()==0||id.birth()<=0||id.nanos()<0||id.nanos()>=1000000000L)
            throw new IOException("Missing file identity");
        return new Stamp(id,b.get(JAVA_SHORT,4)&0170000,b.get(JAVA_LONG,96),
            b.get(JAVA_LONG,64),b.get(JAVA_LONG,72),Short.toUnsignedInt(b.get(JAVA_SHORT,6)));
    }
    private static Stamp stat(int fd)throws IOException{
        try(Arena a=Arena.ofConfined()){
            var b=a.allocate(256,8);
            if(call(Lib.STAT,fd,b)!=0)throw new IOException("Cannot identify open file");
            return decode(b);
        }
    }
    PinnedDirectory(Path path)throws IOException{
        supported();
        if(!path.isAbsolute()||!path.equals(path.normalize()))throw new IOException("Noncanonical directory");
        this.path=path;
        fd=walk(path);
        try{
            var s=stat(fd);
            if(s.type()!=0040000)throw new IOException("Not a directory");
            id=s.id();
        }catch(IOException|RuntimeException e){release(fd);throw e;}
    }
    Stamp current()throws IOException{
        if(closed)throw new IOException("Directory closed");
        int fresh=walk(path);
        try{
            Stamp now=stat(fresh);
            if(!id.equals(now.id())||!now.equals(stat(fd)))throw new IOException("Directory changed: "+path);
            return now;
        }finally{release(fresh);}
    }
    Stamp find(String name)throws IOException{
        if(closed)throw new IOException("Directory closed");
        try(Arena a=Arena.ofConfined()){
            var b=a.allocate(256,8);
            var error=a.allocate(Lib.ERR);
            if(call(Lib.AT,error,fd,a.allocateFrom(leaf(name)),b,0x20)!=0){
                if(error.get(JAVA_INT,Lib.OFFSET)==2)return null; // ENOENT only
                throw new IOException("Cannot identify "+name);
            }
            return decode(b);
        }
    }
    void require(String name,Stamp expected)throws IOException{
        if(expected==null||!expected.equals(find(name)))throw new IOException("Entry changed: "+name);
    }
    Path link(String name,Stamp expected)throws IOException{
        require(name,expected);
        try(Arena a=Arena.ofConfined()){
            var buf=a.allocate(4096);
            long n=call(Lib.LINKTEXT,fd,a.allocateFrom(leaf(name)),buf,4096L);
            if(n<=0||n>=4096)throw new IOException("Invalid link "+name);
            require(name,expected);
            return Path.of(java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(buf.asSlice(0,n).asByteBuffer()).toString());
        }
    }
    byte[] read(String name,Stamp expected,int limit)throws IOException{
        return read(name,expected,limit,()->{});
    }
    byte[] read(String name,Stamp expected,int limit,Check afterOpen)throws IOException{
        if(expected==null||!expected.regular()||expected.size()<0||expected.size()>limit)
            throw new IOException("Missing, oversized or nonregular file: "+name);
        current();
        int file=open(fd,leaf(name),0);
        try{
            if(!expected.equals(stat(file)))throw new IOException("Opened file changed: "+name);
            afterOpen.run();
            byte[] bytes=new byte[(int)expected.size()];
            transfer(file,bytes,false);
            if(!expected.equals(stat(file)))throw new IOException("Open file changed: "+name);
            require(name,expected);
            current();
            return bytes;
        }finally{release(file);}
    }

    // Open a new listing cursor relative to the same pinned directory, never by pathname.
    List<String> names()throws IOException{
        Stamp before=current();
        List<String> result=new ArrayList<>();
        try(Arena a=Arena.ofConfined()){
            int cursor=open(fd,".",DIRECTORY);
            MemorySegment dir;
            try{dir=(MemorySegment)Lib.LIST.invokeExact(cursor);}
            catch(Throwable e){release(cursor);throw new IOException("Cannot list directory",e);}
            if(dir.equals(MemorySegment.NULL)){release(cursor);throw new IOException("Cannot open directory cursor");}
            try{
                var entry=a.allocate(2048,8);
                var out=a.allocate(ADDRESS);
                while(true){
                    if(call(Lib.NEXT,dir,entry,out)!=0)throw new IOException("Directory read failed");
                    if(out.get(ADDRESS,0).equals(MemorySegment.NULL))break;
                    // Darwin 64-bit dirent: d_namlen at 18, d_name at 21.
                    int n=Short.toUnsignedInt(entry.get(JAVA_SHORT,18));
                    if(n==0||n>=1024)throw new IOException("Invalid directory entry length");
                    String name=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                        .decode(entry.asSlice(21,n).asByteBuffer()).toString();
                    if(!name.equals(".")&&!name.equals(".."))result.add(leaf(name));
                }
            }finally{if(call(Lib.FINISH,dir)!=0)throw new IOException("Cannot close directory cursor");}
        }
        if(!before.equals(current()))throw new IOException("Directory changed while listing");
        return result;
    }

    private static void transfer(int file,byte[] bytes,boolean write)throws IOException{
        transfer(file,bytes,write,0);
    }
    private static void transfer(int file,byte[] bytes,boolean write,int start)throws IOException{
        try(Arena a=Arena.ofConfined()){
            var buf=a.allocate(65536);
            var heap=MemorySegment.ofArray(bytes);
            for(int pos=start;pos<bytes.length;){
                long count=Math.min(65536,bytes.length-pos);
                if(write)MemorySegment.copy(heap,pos,buf,0,count);
                long n=call(write?Lib.WRITE:Lib.READ,file,buf,count,(long)pos);
                if(n<=0||n>count)throw new IOException("Incomplete file transfer");
                if(!write)MemorySegment.copy(buf,0,heap,pos,n);
                pos+=(int)n;
            }
        }
    }

    // Anonymous staging has no directory to traverse on discard. Only this handle is closed.
    static final class Scratch implements AutoCloseable {
        private final MemorySegment stream;
        private final int file;
        private final Stamp original;
        private boolean closed;
        Scratch(byte[] bytes)throws IOException{
            supported();
            try{stream=(MemorySegment)Lib.TEMP.invokeExact();}
            catch(Throwable e){throw new IOException("Cannot allocate anonymous staging",e);}
            if(stream.equals(MemorySegment.NULL))throw new IOException("Anonymous staging unavailable");
            try{
                file=(int)call(Lib.NUMBER,stream);
                var empty=stat(file);
                if(!empty.regular()||empty.links()!=0||empty.size()!=0)throw new IOException("Staging is not anonymous");
                transfer(file,bytes,true);
                original=stat(file);
                if(!original.id().equals(empty.id())||original.links()!=0||original.size()!=bytes.length)
                    throw new IOException("Staging changed");
            }catch(IOException|RuntimeException ex){close();throw ex;}
        }
        Path archive()throws IOException{
            check();
            return Path.of("/dev/fd/"+file);
        }
        void check()throws IOException{
            if(closed||!original.equals(stat(file)))throw new IOException("Staging changed");
        }
        public void close()throws IOException{
            if(!closed){
                closed=true;
                if(call(Lib.END,stream)!=0)throw new IOException("Cannot close anonymous staging");
            }
        }
    }
    private void publishingDirectory()throws IOException{
        if(closed)throw new IOException("Directory closed");
        int fresh=walk(path);
        try{
            // Each concurrent clone can change ctime between these two stats.
            // Require the pinned identity on every sample and a stable pair.
            for(int i=0;i<8;i++){
                var pathStamp=stat(fresh);
                var pinned=stat(fd);
                if(!id.equals(pathStamp.id())||!id.equals(pinned.id()))break;
                if(pathStamp.equals(pinned))return;
            }
            throw new IOException("Directory changed: "+path);
        }finally{release(fresh);}
    }
    void publish(String name,Scratch source,Check check)throws IOException{
        try(Arena a=Arena.ofConfined()){
            var dest=a.allocateFrom(leaf(name));
            if(find(name)!=null)throw new FileAlreadyExistsException(name);
            check.run();
            publishingDirectory();
            source.check();
            // Exclusive, atomic clone from an open fd. Never fall back to move, copy or replace.
            if(call(Lib.CLONE,source.file,fd,dest,0)!=0)
                throw new IOException("Exclusive descriptor clone failed (same clone-capable volume required): "+name);
            publishingDirectory();
        }
    }
    // Production primitives. No pathname replacement fallback and no unlink.
    private static final class Storage {
        private static final class Native {
            static MethodHandle checked(String name,MemoryLayout... args){
                return Lib.LINK.downcallHandle(Lib.SYSTEM.findOrThrow(name),
                    FunctionDescriptor.of(JAVA_INT,args),Linker.Option.captureCallState("errno"));
            }
            static final MethodHandle SYNC=checked("fsync",JAVA_INT);
            static final MethodHandle UID=Lib.fn("geteuid",JAVA_INT);
            static final MethodHandle LOCK=checked("flock",JAVA_INT,JAVA_INT);
            static final MethodHandle RENAME=checked("renameatx_np",JAVA_INT,ADDRESS,JAVA_INT,ADDRESS,JAVA_INT);
            static final MethodHandle MKDIR=checked("mkdirat",JAVA_INT,ADDRESS,JAVA_INT);
            static final MethodHandle CREATE=Lib.LINK.downcallHandle(Lib.SYSTEM.findOrThrow("openat"),
                FunctionDescriptor.of(JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT,JAVA_INT),Linker.Option.firstVariadicArg(3));
            static final MethodHandle CONTROL=Lib.LINK.downcallHandle(Lib.SYSTEM.findOrThrow("fcntl"),
                FunctionDescriptor.of(JAVA_INT,JAVA_INT,JAVA_INT,JAVA_LONG),Linker.Option.firstVariadicArg(2),
                Linker.Option.captureCallState("errno"));
        }
        private static void checkedCall(String operation,MethodHandle fn,Object... args)throws IOException{
            try(Arena a=Arena.ofConfined()){
                var state=a.allocate(Lib.ERR);
                Object[] params=new Object[args.length+1];
                params[0]=state;
                System.arraycopy(args,0,params,1,args.length);
                if(call(fn,params)!=0)
                    throw new IOException(operation+" failed, Darwin errno "+state.get(JAVA_INT,Lib.OFFSET));
            }
        }
        private static void ok(long status,String operation)throws IOException{
            if(status!=0)throw new IOException("Darwin settings storage failed at "+operation);
        }
        private static void privateMode(int descriptor,int mode)throws IOException{
            try(Arena a=Arena.ofConfined()){
                var b=a.allocate(256,8);
                ok(call(Lib.STAT,descriptor,b),"owner check");
                if((b.get(JAVA_SHORT,4)&07777)!=mode||b.get(JAVA_INT,16)!=(int)call(Native.UID))
                    throw new IOException("Expected private fixture ownership and mode");
            }
        }
    }
    private static void checked(String operation,MethodHandle fn,Object... args)throws IOException{
        Storage.checkedCall(operation,fn,args);
    }
    void lockSettings()throws IOException{
        current();
        checked("exclusive settings directory lock",Storage.Native.LOCK,fd,2|4);
        current();
    }
    void syncDirectory()throws IOException{
        current();
        checked("directory fsync",Storage.Native.SYNC,fd);
        current();
    }
    private static void flush(int file)throws IOException{
        checked("file fsync",Storage.Native.SYNC,file);
        checked("F_FULLFSYNC",Storage.Native.CONTROL,file,51,0L);
    }
    void privateArchive()throws IOException{
        current();
        Storage.privateMode(fd,0700);
    }
    PinnedDirectory createArchive(String name)throws IOException{
        current();
        try(Arena a=Arena.ofConfined()){
            checked("exclusive backup directory",Storage.Native.MKDIR,fd,a.allocateFrom(leaf(name)),0700);
        }
        Stamp made=find(name);
        var dir=new PinnedDirectory(path.resolve(name));
        try{
            dir.privateArchive();
            if(made==null||!made.id().equals(dir.id)||id.device()!=dir.id.device()||!dir.names().isEmpty())
                throw new IOException("Backup directory changed");
            syncDirectory();
            return dir;
        }catch(Throwable failure){dir.close();throw failure;}
    }
    Stamp createProtected(String name,byte[] bytes)throws IOException{
        privateArchive();
        try(Arena a=Arena.ofConfined()){
            int file=(int)call(Storage.Native.CREATE,fd,a.allocateFrom(leaf(name)),SAFE|2|0x200|0x800,0600);
            if(file<0)throw new IOException("Cannot exclusively create "+name);
            try{
                Storage.privateMode(file,0600);
                Stamp first=stat(file);
                if(!first.regular()||first.links()!=1||first.size()!=0)throw new IOException("Unexpected new entry");
                transfer(file,bytes,true);
                flush(file);
                syncDirectory();
                flush(file);
                Stamp ready=stat(file);
                if(!ready.id().equals(first.id())||ready.links()!=1||
                   !Arrays.equals(bytes,read(name,ready,bytes.length)))throw new IOException("Backup readback failed for "+name);
                return ready;
            }finally{release(file);}
        }
    }
    void fence(String name,Stamp expected)throws IOException{
        require(name,expected);
        if(!expected.regular()||expected.links()!=1)throw new IOException("Untrusted file after exchange");
        int file=open(fd,leaf(name),0);
        try{
            if(!expected.equals(stat(file)))throw new IOException("File changed during fence");
            flush(file);
            require(name,expected);
        }finally{release(file);}
    }
    // RENAME_SWAP preserves the displaced entry and never creates a missing-name interval.
    // There is no expected-inode argument. The caller must inspect both names after return.
    void exchange(String live,Stamp before,PinnedDirectory archive,String slot,Stamp candidate,Check lastGap)
            throws IOException{
        try(Arena a=Arena.ofConfined()){
            var left=a.allocateFrom(leaf(live));
            var right=a.allocateFrom(leaf(slot));
            current();archive.privateArchive();
            if(id.device()!=archive.id.device())throw new IOException("Cross-volume swap refused");
            archive.require(slot,candidate);
            require(live,before);
            lastGap.run();
            checked("atomic settings exchange (no fallback)",Storage.Native.RENAME,fd,left,archive.fd,right,0x02|0x10);
        }
    }
    public void close()throws IOException{
        if(!closed){closed=true;release(fd);}
    }
}
