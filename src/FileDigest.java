import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.security.*;
import java.util.HexFormat;
import static java.lang.foreign.ValueLayout.*;

// CommonCrypto's C ABI on Apple Silicon. Keep each context thread-confined,
// without pinning the Java heap while a large archive is being processed.
final class FileDigest implements AutoCloseable {
    private record Algorithm(MethodHandle init,MethodHandle update,MethodHandle finish,int size){}
    private static final class Apple {
        static final SymbolLookup lib=SymbolLookup.libraryLookup("/usr/lib/libSystem.B.dylib",Arena.global());
        static MethodHandle bind(String name,MemoryLayout... arguments){
            return Linker.nativeLinker().downcallHandle(lib.findOrThrow(name),FunctionDescriptor.of(JAVA_INT,arguments));
        }
        static Algorithm bind(String prefix,int size){
            return new Algorithm(bind(prefix+"_Init",ADDRESS),bind(prefix+"_Update",ADDRESS,ADDRESS,JAVA_INT),
                bind(prefix+"_Final",ADDRESS,ADDRESS),size);
        }
        static final Algorithm SHA512=bind("CC_SHA512",64),SHA1=bind("CC_SHA1",20);
    }
    private static final boolean USE_APPLE=loadApple();
    private static boolean loadApple(){
        if(!System.getProperty("os.name").startsWith("Mac"))return false;
        try{
            boolean available=Apple.SHA512!=null&&Apple.SHA1!=null;
            if(available)Diagnostics.info("File hashing via Apple CommonCrypto");
            return available;
        }catch(LinkageError|RuntimeException unavailable){
            Diagnostics.failure("CommonCrypto unavailable, using Java file hashing",unavailable);
            return false;
        }
    }
    private final MessageDigest javaDigest;
    private final Algorithm nativeDigest;
    private final Arena arena;
    private MemorySegment context,buffer;
    FileDigest(String algorithm)throws IOException{
        if(!USE_APPLE){
            nativeDigest=null;arena=null;
            try{javaDigest=MessageDigest.getInstance(algorithm);}
            catch(NoSuchAlgorithmException e){throw new IOException(e);}
            return;
        }
        javaDigest=null;
        nativeDigest=switch(algorithm){
            case "SHA-512"->Apple.SHA512;
            case "SHA-1"->Apple.SHA1;
            default->throw new IOException("Unsupported file digest "+algorithm);
        };
        arena=Arena.ofConfined();
        try{
            // CommonDigest.h defines 26 64-bit words for CC_SHA512_CTX
            // and 24 32-bit words for CC_SHA1_CTX.
            context=arena.allocate(26*8,8);
            if((int)nativeDigest.init.invokeExact(context)!=1)throw new IOException("Digest initialization failed");
        }catch(Throwable ex){arena.close();throw failure(ex);}
    }
    private static IOException failure(Throwable error){
        if(error instanceof Error fatal)throw fatal;
        return new IOException("File digest failed",error);
    }
    void update(byte[] bytes)throws IOException{update(bytes,bytes.length);}
    void update(byte[] bytes,int count)throws IOException{
        java.util.Objects.checkFromIndexSize(0,count,bytes.length);
        if(javaDigest!=null){javaDigest.update(bytes,0,count);return;}
        try{
            if(buffer==null)buffer=arena.allocate(Math.clamp(count,4096,131072),8);
            for(int pos=0;pos<count;){
                int size=Math.min(count-pos,(int)buffer.byteSize());
                MemorySegment.copy(bytes,pos,buffer,JAVA_BYTE,0,size);
                if((int)nativeDigest.update.invokeExact(context,buffer,size)!=1)throw new IOException("Digest update failed");
                pos+=size;
            }
        }catch(Throwable ex){throw failure(ex);}
    }
    String finish()throws IOException{
        if(javaDigest!=null)return HexFormat.of().formatHex(javaDigest.digest());
        try{
            var output=arena.allocate(nativeDigest.size);
            if((int)nativeDigest.finish.invokeExact(output,context)!=1)throw new IOException("Digest finalization failed");
            return HexFormat.of().formatHex(output.toArray(JAVA_BYTE));
        }catch(Throwable ex){throw failure(ex);}
    }
    public void close(){if(arena!=null)arena.close();}
}
