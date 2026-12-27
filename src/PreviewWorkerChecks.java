import java.io.IOException;
import java.util.concurrent.*;
import javax.swing.SwingUtilities;

// Offline regression for the macOS monitor. Only signal a child we just launched.
final class PreviewWorkerChecks {
    static void stall(boolean cancel)throws Exception{
        Process process=PreviewClient.launch(false);
        try(var child=new PreviewClient.Child(process)){
            child.send("ping");
            child.read(false,s->{},12);
            if(new ProcessBuilder("/bin/kill","-STOP",Long.toString(process.pid())).start().waitFor()!=0)
                throw new AssertionError("Could not pause verifier");
            var waiting=new FutureTask<>(()->child.read(false,s->{},2));
            var thread=Thread.ofPlatform().daemon().start(waiting);
            var tick=new CountDownLatch(1);
            SwingUtilities.invokeLater(tick::countDown);
            if(!tick.await(1,TimeUnit.SECONDS))throw new AssertionError("Window thread blocked");
            if(cancel)thread.interrupt();
            try{
                waiting.get(5,TimeUnit.SECONDS);
                throw new AssertionError("Unexpected response from paused verifier");
            }catch(ExecutionException failure){
                if(cancel ? !(failure.getCause() instanceof InterruptedException)
                          : !(failure.getCause() instanceof PreviewClient.Unresponsive))throw failure;
            }
        }
        if(!process.waitFor(3,TimeUnit.SECONDS))throw new AssertionError("Orphaned verifier");
    }
    public static void main(String[] args)throws Exception{
        if(!System.getProperty("os.name").startsWith("Mac"))return;
        SwingUtilities.invokeAndWait(()->{});
        stall(true);
        stall(false);
        try(var child=new PreviewClient.Child(PreviewClient.launch(true))){
            child.send("ping");
            var mode=new StringBuilder();
            child.read(false,mode::append,12);
            if(!mode.toString().contains("interpreted mode"))throw new AssertionError(mode);
            child.send("install");
            try{
                child.read(false,s->{},12);
                throw new AssertionError("Accepted install with no plan");
            }catch(PreviewClient.InstallStopped failure){
                if(!failure.getMessage().contains("No installable preview"))throw failure;
            }
            child.send("ping");
            child.read(false,s->{},12);
        }
        System.out.println("PASS verifier cancellation, timeout, compatibility mode and install guard");
    }
}
