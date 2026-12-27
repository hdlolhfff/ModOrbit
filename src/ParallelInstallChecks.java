import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

// Synthetic files only. Hold siblings at their exclusive writes to prove
// actual overlap, then create a collision after the directory preflight.
final class ParallelInstallChecks {
    public static void main(String[] args)throws Exception{
        if(Installer.INSTALL_WIDTH<2)throw new AssertionError("Run with at least 1536 MiB heap");
        Path base=Files.createTempDirectory("parallel-install-").toRealPath();
        for(boolean collision:new boolean[]{false,true}){
            Path root=Files.createDirectory(base.resolve("race-"+collision));
            Path mods=Files.createDirectory(root.resolve("mods"));
            var ready=new CountDownLatch(2);
            var writerIds=ConcurrentHashMap.<Long>newKeySet();
            try(var installer=new Tests(root){
                @Override void atExclusiveWrite(String name)throws IOException{
                    if(name.equals("consumer.jar")){
                        if(!Files.exists(mods.resolve("first.jar"))||!Files.exists(mods.resolve("second.jar")))
                            throw new AssertionError("Consumer published before its providers");
                        return;
                    }
                    writerIds.add(Thread.currentThread().threadId());
                    ready.countDown();
                    try{
                        if(!ready.await(5,TimeUnit.SECONDS))throw new IOException("No concurrent write");
                    }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException(e);}
                    if(collision&&name.equals("second.jar"))
                        Files.writeString(mods.resolve(name),"another installer",StandardOpenOption.CREATE_NEW);
                }
            }){
                var first=Tests.jar("first","");
                var second=Tests.jar("second","");
                installer.offer("consumer",Tests.jar("consumer",",\"depends\":{\"first\":\"*\"}"),new Resolver.Need("second",""));
                installer.offer("second",second);
                installer.offer("first",first);
                installer.prepare();
                if(collision)OneClientTests.reject(installer::install,"Verified writes [first.jar]");
                else installer.install();
                Tests.check(writerIds.size()==2,"two concurrent writers");
                Tests.check(Arrays.equals(first,Files.readAllBytes(mods.resolve("first.jar"))),"first JAR");
                Tests.check(Files.exists(mods.resolve("consumer.jar"))!=collision,"dependency gate");
                Tests.check(collision?Files.readString(mods.resolve("second.jar")).equals("another installer"):
                    Arrays.equals(second,Files.readAllBytes(mods.resolve("second.jar"))),"second JAR preserved");
                OneClientTests.reject(installer::install,"already consumed");
            }
        }
        System.out.println("PASS parallel writes, dependency levels, collision and partial failure");
    }
}
