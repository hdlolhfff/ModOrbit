import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.file.StandardOpenOption.*;

// Local only. Flush each record so the last completed step survives a crash.
final class Diagnostics {
    static final String VERSION=version();
    private static String version(){
        try(var input=Diagnostics.class.getResourceAsStream("/modorbit-version.txt")){
            return input==null?"dev":new String(input.readAllBytes(),java.nio.charset.StandardCharsets.US_ASCII).strip();
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static final long LIMIT=2L<<20;
    private static final Pattern QUERY=Pattern.compile("(https?://[^\\s?]+)\\?\\S+");
    private static final Pattern SECRET=Pattern.compile("(?i)(bearer|access[_-]?token|authorization|password|refresh[_-]?token)[\\s:=]+(?:(?:basic|bearer)\\s+)?[^\\s,]+");
    private static Path folder;
    private static boolean warned;
    static Path folder()throws IOException{
        if(folder==null)throw new IOException("Unable to create the ModOrbit log folder.");
        return folder;
    }
    static void start(){
        Thread.setDefaultUncaughtExceptionHandler((thread,error)->{
            failure("Uncaught exception in "+thread.getName(),error);
            error.printStackTrace();
        });
        try{
            String os=System.getProperty("os.name");
            var home=Path.of(System.getProperty("user.home"));
            Path path=os.startsWith("Mac")?home.resolve("Library/Logs/ModOrbit"):
                Path.of(System.getenv().getOrDefault("LOCALAPPDATA",home.toString()),"ModOrbit","Logs");
            Files.createDirectories(path);
            if(Files.isSymbolicLink(path))throw new IOException("Redirected log directory");
            folder=path;
            info("Starting ModOrbit "+VERSION+" pid="+ProcessHandle.current().pid()+" "+os+" "+
                System.getProperty("os.version")+" "+System.getProperty("os.arch")+" Java "+Runtime.version()+
                " heapMiB="+(Runtime.getRuntime().maxMemory()>>20)+" workers="+PreviewWork.PAGES+" jars="+PreviewWork.ARCHIVES);
            Runtime.getRuntime().addShutdownHook(new Thread(()->info("Process shutting down"),"ModOrbit shutdown"));
        }catch(Exception e){System.err.println("Logging unavailable. "+e);}
    }
    static void failure(String operation,Throwable failure){
        var buffer=new StringWriter();
        failure.printStackTrace(new PrintWriter(buffer));
        info("ERROR "+operation+"\n"+buffer);
    }
    private static Path file(int index){return folder.resolve(index==0?"ModOrbit.log":"ModOrbit."+index+".log");}
    static synchronized void info(String message){
        if(folder==null)return;
        try{
            if(message.length()>32768)message=message.substring(0,32768)+"…";
            message=message.replace(System.getProperty("user.home"),"~");
            message=QUERY.matcher(message).replaceAll("$1?[redacted]");
            message=SECRET.matcher(message).replaceAll("$1 [redacted]");
            String line=Instant.now()+" ["+Thread.currentThread().getName()+"] "+message.strip()+"\n";
            if(Files.isRegularFile(file(0),LinkOption.NOFOLLOW_LINKS)&&Files.size(file(0))>=LIMIT){
                for(int i=2;i>=0;i--)if(Files.isRegularFile(file(i),LinkOption.NOFOLLOW_LINKS))
                    Files.move(file(i),file(i+1),StandardCopyOption.REPLACE_EXISTING);
            }
            Files.writeString(file(0),line,CREATE,APPEND,LinkOption.NOFOLLOW_LINKS);
        }catch(Exception e){
            if(!warned){warned=true;System.err.println("Cannot write ModOrbit diagnostics. "+e);}
        }
    }
    static void watchUi(){
        // A stalled event queue cannot run a Swing timer. Keep only one
        // pending probe and report once per stall, without capturing arguments.
        Thread.ofPlatform().daemon().name("ModOrbit diagnostics").start(()->{
            var pending=new java.util.concurrent.atomic.AtomicBoolean();
            int missed=0;
            while(!Thread.currentThread().isInterrupted()){
                try{Thread.sleep(5000);}catch(InterruptedException e){return;}
                if(pending.compareAndSet(false,true)){
                    missed=0;
                    java.awt.EventQueue.invokeLater(()->pending.set(false));
                }else if(++missed==3){
                    var trace=new StringBuilder("UI unresponsive for at least 15 seconds");
                    Thread.getAllStackTraces().forEach((thread,frames)->{
                        String name=thread.getName();
                        if(name.startsWith("AWT-EventQueue")||name.startsWith("ModOrbit ")){
                            trace.append("\n").append(name).append(" ").append(thread.getState());
                            for(var frame:frames)trace.append("\n  at ").append(frame);
                        }
                    });
                    info(trace.toString());
                }
            }
        });
    }
}
