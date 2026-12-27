import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

// A blocked JVM cannot run its own watchdog. Monitor the preview from the
// window's JVM, separately from network timeouts and archive progress.
final class PreviewClient implements AutoCloseable {
    private final Consumer<String> log;
    private final PreviewEngine local;
    private Child child;
    private volatile boolean interpreted;
    boolean compatibilityMode(){return interpreted;}
    PreviewClient(Consumer<String> log){
        this.log=log;
        local=System.getProperty("os.name").startsWith("Mac")?null:new PreviewEngine(log);
    }
    static Process launch(boolean safe)throws IOException{
        var command=new ArrayList<String>();
        if(System.getProperty("jpackage.app-path")!=null){
            command.add(ProcessHandle.current().info().command().orElseThrow(()->new IOException("Missing app executable")));
        }else{
            command.add(Path.of(System.getProperty("java.home"),"bin","java").toString());
            command.addAll(List.of("--enable-native-access=ALL-UNNAMED","-XX:TieredStopAtLevel=1",
                "-XX:CompileCommand=exclude,java.lang.StringLatin1::indexOfChar",
                "-Duser.home="+System.getProperty("user.home"),"-Djava.io.tmpdir="+System.getProperty("java.io.tmpdir"),
                "-cp",System.getProperty("java.class.path"),"ModOrbit"));
        }
        command.add(PreviewWorker.MODE);
        var builder=new ProcessBuilder(command).redirectErrorStream(true);
        // Keep the JIT for JSON, TLS and archive inspection. Avoid switching
        // hot loops mid-execution and compiling the foreign memory code that
        // stalled during parallel verification on Apple Silicon.
        String mode=safe?" -Xint":" -XX:-UseOnStackReplacement"+
            " -XX:CompileCommand=exclude,jdk.internal.foreign.*::*"+
            " -XX:CompileCommand=exclude,java.lang.StringCoding::*";
        builder.environment().merge("JAVA_TOOL_OPTIONS","-Djava.awt.headless=true -Dapple.awt.UIElement=true"+mode,
            (old,flags)->old+" "+flags);
        return builder.start();
    }
    static void smoke()throws Exception{
        for(boolean interpreted:new boolean[]{false,true}){
            try(var child=new Child(launch(interpreted))){
                child.send("ping");
                child.read(false,System.out::println,12);
            }
        }
    }
    static final class InstallStopped extends IOException{
        InstallStopped(String reason){super(reason);}
    }
    static final class Unresponsive extends IOException{
        Unresponsive(String reason){super(reason);}
    }
    static final class Child implements AutoCloseable{
        private final Process process;
        private final PrintWriter input;
        private final BlockingQueue<String> messages=new LinkedBlockingQueue<>();
        private volatile long lastSignal=System.nanoTime();
        Child(Process process){
            this.process=process;
            input=new PrintWriter(process.getOutputStream(),true,UTF_8);
            Thread.ofPlatform().daemon().name("ModOrbit verification monitor").start(()->{
                try(var reader=process.inputReader(UTF_8)){
                    for(String line;(line=reader.readLine())!=null;){
                        if(!line.startsWith("MO521 "))continue; // JVM startup output
                        lastSignal=System.nanoTime();
                        if(!line.equals("MO521 pulse"))messages.add(line.substring(6));
                    }
                }catch(IOException error){
                    if(process.isAlive())Diagnostics.failure("Verification pipe",error);
                }finally{messages.add("exit");}
            });
        }
        void send(String command)throws IOException{
            input.println(command);
            if(input.checkError())throw new Unresponsive("Verification process disconnected");
        }
        PreviewEngine.Summary read(boolean installing,Consumer<String> log,long timeoutSeconds)throws Exception{
            boolean warned=false;
            while(true){
                String message=messages.poll(250,TimeUnit.MILLISECONDS);
                if(message==null){
                    if(installing&&!warned&&System.nanoTime()-lastSignal>TimeUnit.SECONDS.toNanos(15)){
                        warned=true;
                        log.accept("The installer has stopped responding. Installation will not be restarted automatically.");
                    }
                    if(!installing&&System.nanoTime()-lastSignal>TimeUnit.SECONDS.toNanos(timeoutSeconds))
                        throw new Unresponsive("Verification stopped responding for "+timeoutSeconds+" seconds");
                    continue;
                }
                String[] fields=message.split(" ",-1);
                switch(fields[0]){
                    case "log" -> log.accept(PreviewWorker.decode(fields[1]));
                    case "trace" -> Diagnostics.info(PreviewWorker.decode(fields[1]));
                    case "stopped" -> throw new InstallStopped(PreviewWorker.decode(fields[1]));
                    case "failed" -> throw new IOException(PreviewWorker.decode(fields[1]));
                    case "exit" -> throw new Unresponsive("Verification process exited unexpectedly");
                    case "done" -> {return null;}
                    case "ready" -> {
                        String ids=PreviewWorker.decode(fields[3]);
                        return new PreviewEngine.Summary(Integer.parseInt(fields[1]),PreviewWorker.decode(fields[2]),
                            ids.isEmpty()?Set.of():Set.of(ids.split(",")));
                    }
                    default -> throw new IOException("Invalid verification response");
                }
            }
        }
        public void close(){if(process.isAlive())process.destroyForcibly();}
    }
    PreviewEngine.Summary prepare(ModOrbit.Selection selection,boolean updates)throws Exception{
        if(local!=null)return local.prepare(selection,updates);
        // Only a preview may be replayed. Keep a successful fallback worker
        // in compatibility mode for subsequent requests in this session.
        boolean retried=false;
        while(true){
            PreviewWork.checkpoint();
            if(child==null){
                interpreted=retried;
                child=new Child(launch(interpreted));
                Diagnostics.info("Verification pid="+child.process.pid()+" interpreted="+interpreted);
            }
            try{
                child.send(PreviewWorker.request(selection,updates));
                var summary=child.read(false,log,12);
                if((summary==null)!=updates)throw new IOException("Incomplete preview response");
                return summary;
            }catch(Unresponsive interrupted){
                close();
                if(retried)throw interrupted;
                retried=true;
                log.accept(interrupted.getMessage()+". Retrying preview once in compatibility mode. This can take longer.");
            }catch(Exception error){close();throw error;}
        }
    }
    void install()throws Exception{
        if(local!=null){local.install();return;}
        if(child==null)throw new IOException("Preview expired. Preview again.");
        // Never time out, automatically repeat or replace a confirmed write.
        boolean keepCache=false;
        try{
            log.accept("Installing verified files. Keep Minecraft closed.");
            child.send("install");
            child.read(true,log,0);
        }catch(InstallStopped stopped){
            // The worker already closed the plan. Retain only its bounded
            // download cache for a user-requested, fully revalidated preview.
            keepCache=true;
            throw stopped;
        }catch(Unresponsive lost){
            throw new IOException("Installation interrupted. Check the destination before previewing again.",lost);
        }finally{if(!keepCache)close();}
    }
    void discard(){
        try{
            if(local!=null)local.close();
            else if(child!=null)child.send("drop");
        }catch(IOException e){Diagnostics.failure("Discard preview",e);close();}
    }
    public void close(){
        if(child!=null){child.close();child=null;}
        if(local!=null)try{local.close();}catch(IOException e){Diagnostics.failure("Close preview",e);}
    }
}
