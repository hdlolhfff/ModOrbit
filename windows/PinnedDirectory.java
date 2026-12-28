import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import static java.lang.foreign.ValueLayout.*;
import static java.nio.file.StandardOpenOption.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.charset.StandardCharsets.UTF_16LE;

// Compiled instead of the Darwin implementation on Windows x64. Keep directory
// handles open without delete sharing, including each ancestor. Reparse points
// are never traversed. Only ManagedJars can interpret a leaf symbolic link.
final class PinnedDirectory implements AutoCloseable {
    record Id(int device,long inode,long birth,long nanos){}
    record Stamp(Id id,int type,long size,long change,long nanos,int links){
        boolean regular(){return type==0100000;}
        boolean link(){return type==0120000;}
    }
    interface Check {void run()throws IOException;}
    final Path path;
    final Id id;
    private final List<MemorySegment> chain=new ArrayList<>();
    private MemorySegment mutex;
    private static final MemorySegment NULL=MemorySegment.NULL;
    private static final Linker LINK=Linker.nativeLinker();
    private static final SymbolLookup DLL=SymbolLookup.libraryLookup(
        Path.of(System.getenv("SystemRoot"),"System32","kernel32.dll"),Arena.global());
    private static MethodHandle api(String name,MemoryLayout result,MemoryLayout... args){
        return LINK.downcallHandle(DLL.findOrThrow(name),FunctionDescriptor.of(result,args));
    }
    private static final MethodHandle OPEN=api("CreateFileW",ADDRESS,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS),
        INFO=api("GetFileInformationByHandle",JAVA_INT,ADDRESS,ADDRESS),
        CLOSE=api("CloseHandle",JAVA_INT,ADDRESS),
        MUTEX=api("CreateMutexW",ADDRESS,ADDRESS,JAVA_INT,ADDRESS),
        WAIT=api("WaitForSingleObject",JAVA_INT,ADDRESS,JAVA_INT),
        RELEASE=api("ReleaseMutex",JAVA_INT,ADDRESS),
        REPLACE=api("ReplaceFileW",JAVA_INT,ADDRESS,ADDRESS,ADDRESS,JAVA_INT,ADDRESS,ADDRESS);
    private static Object call(MethodHandle method,Object... args)throws IOException{
        try{return method.invokeWithArguments(args);}
        catch(Throwable error){throw new IOException("Windows file operation failed",error);}
    }
    private static void checked(MethodHandle method,Object... args)throws IOException{
        if((int)call(method,args)==0)throw new IOException("Windows refused file operation");
    }
    static void supported()throws IOException{
        if(!System.getProperty("os.name").startsWith("Windows")||ADDRESS.byteSize()!=8)
            throw new IOException("Windows x64 required");
    }
    private static MemorySegment open(Path p,boolean pin)throws IOException{
        return open(p,pin,0x80);
    }
    private static MemorySegment open(Path p,boolean pin,int access)throws IOException{
        try(var a=Arena.ofConfined()){
            var handle=(MemorySegment)call(OPEN,a.allocateFrom(p.toString(),UTF_16LE),access,pin?3:7,NULL,3,0x02200000,NULL);
            if(handle.address()==-1L)throw new IOException("Cannot open "+p);
            return handle;
        }
    }
    private static long pair(MemorySegment b,int high,int low){
        return ((long)b.get(JAVA_INT,high)<<32)|Integer.toUnsignedLong(b.get(JAVA_INT,low));
    }
    private static Stamp stat(MemorySegment handle)throws IOException{
        try(var a=Arena.ofConfined()){
            var b=a.allocate(52,4);
            checked(INFO,handle,b);
            int attr=b.get(JAVA_INT,0);
            int type=(attr&0x400)!=0?0120000:(attr&16)!=0?0040000:0100000;
            var id=new Id(b.get(JAVA_INT,28),pair(b,44,48),0,0);
            if(id.inode()==0)throw new IOException("Missing file identity");
            return new Stamp(id,type,pair(b,32,36),pair(b,24,20),0,b.get(JAVA_INT,40));
        }
    }
    private static void leaf(String s)throws IOException{
        if(s.isEmpty()||s.endsWith(".")||s.endsWith(" ")||s.indexOf('/')>=0||s.indexOf('\\')>=0||s.indexOf(':')>=0||
            s.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])([.].*)?"))throw new IOException("Unsafe Windows filename");
    }
    PinnedDirectory(Path path)throws IOException{
        supported();
        if(!path.isAbsolute()||!path.normalize().equals(path)||path.toString().startsWith("\\\\"))
            throw new IOException("Expected a local absolute path");
        this.path=path;
        try{
            Path p=path.getRoot();
            for(int i=-1;i<path.getNameCount();i++){
                if(i>=0){leaf(path.getName(i).toString());p=p.resolve(path.getName(i));}
                var handle=open(p,true);
                chain.add(handle);
                if(stat(handle).type()!=0040000)throw new IOException("Redirected directory "+p);
            }
            id=stat(chain.getLast()).id();
        }catch(Throwable failure){close();throw failure;}
    }
    Stamp current()throws IOException{
        if(chain.isEmpty())throw new IOException("Directory closed");
        Stamp s=stat(chain.getLast());
        if(!s.id().equals(id)||s.type()!=0040000)throw new IOException("Directory changed");
        return s;
    }
    Stamp find(String name)throws IOException{
        current();leaf(name);
        Path file=path.resolve(name);
        if(Files.notExists(file,NOFOLLOW_LINKS))return null;
        var h=open(file,false);
        try{return stat(h);}finally{checked(CLOSE,h);}
    }
    void require(String name,Stamp expected)throws IOException{
        if(expected==null||!expected.equals(find(name)))throw new IOException("Entry changed "+name);
    }
    Path link(String name,Stamp expected)throws IOException{
        require(name,expected);
        Path result=Files.readSymbolicLink(path.resolve(name));
        require(name,expected);
        return result;
    }
    List<String> names()throws IOException{
        current();
        try(var list=Files.list(path)){return list.map(p->p.getFileName().toString()).sorted().toList();}
    }
    byte[] read(String name,Stamp expected,int limit)throws IOException{return read(name,expected,limit,()->{});}
    byte[] read(String name,Stamp expected,int limit,Check hook)throws IOException{
        require(name,expected);
        if(!expected.regular()||expected.size()<0||expected.size()>limit)throw new IOException("Invalid or oversized "+name);
        var h=open(path.resolve(name),true);
        try(var in=Files.newInputStream(path.resolve(name),READ,NOFOLLOW_LINKS)){
            if(!stat(h).equals(expected))throw new IOException("File changed before read");
            hook.run();
            byte[] data=in.readNBytes((int)expected.size()+1);
            if(data.length!=expected.size()||!expected.equals(stat(h)))throw new IOException("File changed during read");
            require(name,expected);
            return data;
        }finally{checked(CLOSE,h);}
    }
    private static UserPrincipal user()throws IOException{
        return FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(
            ProcessHandle.current().info().user().orElseThrow());
    }
    private static FileAttribute<List<AclEntry>> privateAcl()throws IOException{
        var entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(user())
            .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        return new FileAttribute<>(){
            public String name(){return "acl:acl";}
            public List<AclEntry> value(){return List.of(entry);}
        };
    }
    private static final SymbolLookup ADV=SymbolLookup.libraryLookup(
        Path.of(System.getenv("SystemRoot"),"System32","advapi32.dll"),Arena.global());
    private static MethodHandle security(String name,MemoryLayout... args){
        return LINK.downcallHandle(ADV.findOrThrow(name),FunctionDescriptor.of(JAVA_INT,args));
    }
    private static final MethodHandle LOOKUP=security("LookupAccountNameW",ADDRESS,ADDRESS,ADDRESS,ADDRESS,ADDRESS,ADDRESS,ADDRESS),
        INIT=security("InitializeAcl",ADDRESS,JAVA_INT,JAVA_INT),
        GRANT=security("AddAccessAllowedAce",ADDRESS,JAVA_INT,JAVA_INT,ADDRESS),
        SET=security("SetNamedSecurityInfoW",ADDRESS,JAVA_INT,JAVA_INT,ADDRESS,ADDRESS,ADDRESS,ADDRESS);
    private static void restrict(Path p)throws IOException{
        // Protect the DACL from inherited grants before writing private bytes.
        try(var a=Arena.ofConfined()){
            var sid=a.allocate(68,4);
            var domain=a.allocate(1024,2);
            checked(LOOKUP,NULL,a.allocateFrom(user().getName(),UTF_16LE),sid,a.allocateFrom(JAVA_INT,68),
                domain,a.allocateFrom(JAVA_INT,512),a.allocate(JAVA_INT));
            var acl=a.allocate(256,4);
            checked(INIT,acl,256,2);
            checked(GRANT,acl,2,0x1f01ff,sid);
            if((int)call(SET,a.allocateFrom(p.toString(),UTF_16LE),1,0x80000004,NULL,NULL,acl,NULL)!=0)
                throw new IOException("Cannot protect "+p);
        }
        var acl=Files.getFileAttributeView(p,AclFileAttributeView.class,NOFOLLOW_LINKS);
        if(!acl.getAcl().equals(privateAcl().value()))throw new IOException("Cannot protect backup "+p);
    }
    private static void write(Path p,byte[] data)throws IOException{
        try(var channel=FileChannel.open(p,Set.of(CREATE_NEW,WRITE,NOFOLLOW_LINKS),privateAcl())){
            restrict(p);
            ByteBuffer b=ByteBuffer.wrap(data);
            while(b.hasRemaining())channel.write(b);
            channel.force(true);
        }
    }
    static final class Scratch implements AutoCloseable {
        final byte[] data;
        private Path archive;
        private boolean closed;
        void check()throws IOException{
            if(closed)throw new IOException("Staging changed");
        }
        Scratch(byte[] bytes){data=bytes;}
        Path archive()throws IOException{
            check();
            if(archive==null){
                Path p=Path.of(System.getProperty("java.io.tmpdir")).resolve("modorbit-"+UUID.randomUUID()+".jar");
                write(p,data);archive=p;
            }
            return archive;
        }
        public void close()throws IOException{
            if(closed)return;
            closed=true;
            if(archive!=null)Files.deleteIfExists(archive);
        }
    }
    void publish(String name,Scratch source,Check check)throws IOException{
        if(find(name)!=null)throw new FileAlreadyExistsException(name);
        check.run();current();source.check();
        // CreateHardLink is exclusive. Keep staging outside the active mods list.
        Path tmp=path.resolve(".modorbit-"+UUID.randomUUID()+".tmp");
        write(tmp,source.data);
        try{
            if(!Arrays.equals(source.data,Files.readAllBytes(tmp)))throw new IOException("Staged content changed");
            Files.createLink(path.resolve(name),tmp);
        }finally{Files.delete(tmp);}
    }
    void lockSettings()throws IOException{
        current();
        try(var a=Arena.ofConfined()){
            var h=(MemorySegment)call(MUTEX,NULL,0,a.allocateFrom("Local\\ModOrbit-"+id.device()+"-"+id.inode(),UTF_16LE));
            if(h.address()==0)throw new IOException("Settings lock unavailable");
            int r=(int)call(WAIT,h,0);
            if(r!=0&&r!=128){checked(CLOSE,h);throw new IOException("Settings are busy");}
            mutex=h;
        }
    }
    void syncDirectory()throws IOException{current();}
    void privateArchive()throws IOException{
        current();
        var acl=Files.getFileAttributeView(path,AclFileAttributeView.class,NOFOLLOW_LINKS);
        if(!acl.getAcl().equals(privateAcl().value()))throw new IOException("Untrusted backup directory");
    }
    PinnedDirectory createArchive(String name)throws IOException{
        current();leaf(name);
        var p=Files.createDirectory(path.resolve(name),privateAcl());
        var d=new PinnedDirectory(p);
        try{restrict(p);d.privateArchive();return d;}catch(Throwable failure){d.close();throw failure;}
    }
    Stamp createProtected(String name,byte[] bytes)throws IOException{
        privateArchive();leaf(name);
        write(path.resolve(name),bytes);
        Stamp stamp=find(name);
        if(!Arrays.equals(bytes,read(name,stamp,bytes.length)))throw new IOException("Backup changed");
        return stamp;
    }
    void fence(String name,Stamp expected)throws IOException{
        require(name,expected);
        if(!expected.regular()||expected.links()!=1)throw new IOException("Unexpected file after exchange");
        try(var channel=FileChannel.open(path.resolve(name),WRITE,NOFOLLOW_LINKS)){channel.force(true);}
        require(name,expected);
    }
    // ReplaceFileW may recompute inherited grants using the private staging
    // folder, leaving the live file inaccessible. Preserve the original DACL
    // (including explicit denies) without changing the archive or its parents.
    private static final int DACL_SECURITY_INFORMATION=4,READ_CONTROL=0x20000,WRITE_DAC=0x40000;
    private static final int SE_DACL_AUTO_INHERITED=0x400,SE_DACL_AUTO_INHERIT_REQ=0x100;
    private static final MethodHandle GET_DACL=security("GetKernelObjectSecurity",ADDRESS,JAVA_INT,ADDRESS,JAVA_INT,ADDRESS),
        SET_DACL=security("SetKernelObjectSecurity",ADDRESS,JAVA_INT,ADDRESS);
    private static MemorySegment dacl(Path file,Stamp expected,Arena a)throws IOException{
        var h=open(file,false,READ_CONTROL|0x80);
        try{
            if(!stat(h).equals(expected))throw new IOException("File changed before reading permissions");
            var size=a.allocate(JAVA_INT);
            call(GET_DACL,h,DACL_SECURITY_INFORMATION,NULL,0,size);
            int length=size.get(JAVA_INT,0);
            if(length<20||length>131072)throw new IOException("Cannot read permissions");
            var sd=a.allocate(length,4);
            checked(GET_DACL,h,DACL_SECURITY_INFORMATION,sd,length,size);
            // SECURITY_DESCRIPTOR_RELATIVE.Control is a WORD at offset 2.
            // Request inheritance processing only if it was already enabled.
            short control=sd.get(JAVA_SHORT,2);
            if((control&SE_DACL_AUTO_INHERITED)!=0)
                sd.set(JAVA_SHORT,2,(short)(control|SE_DACL_AUTO_INHERIT_REQ));
            return sd;
        }finally{checked(CLOSE,h);}
    }
    void exchange(String live,Stamp before,PinnedDirectory archive,String slot,Stamp candidate,Check lastGap)throws IOException{
        archive.privateArchive();
        require(live,before);archive.require(slot,candidate);
        if(id.device()!=archive.id.device())throw new IOException("Cross-volume replacement refused");
        var backup=archive.path.resolve("displaced-"+UUID.randomUUID());
        var next=archive.path.resolve(slot);
        try(var a=Arena.ofConfined()){
            // Keep WRITE_DAC on the verified candidate across the rename.
            // Reopening by name could fail or target a different file.
            var h=open(next,false,WRITE_DAC|0x80);
            try{
                lastGap.run();
                require(live,before);archive.require(slot,candidate);
                if(!stat(h).equals(candidate))throw new IOException("Replacement changed");
                var descriptor=dacl(path.resolve(live),before,a);
                checked(REPLACE,a.allocateFrom(path.resolve(live).toString(),UTF_16LE),a.allocateFrom(next.toString(),UTF_16LE),
                    a.allocateFrom(backup.toString(),UTF_16LE),0,NULL,NULL);
                checked(SET_DACL,h,DACL_SECURITY_INFORMATION,descriptor);
            }finally{checked(CLOSE,h);}
            Files.move(backup,next);
            restrict(next);
        }
    }
    public void close()throws IOException{
        if(mutex!=null){checked(RELEASE,mutex);checked(CLOSE,mutex);mutex=null;}
        while(!chain.isEmpty())checked(CLOSE,chain.removeLast());
    }
}
