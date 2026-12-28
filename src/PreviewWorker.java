import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

// No sockets, persisted plans or Java object deserialization. Requests travel
// over the private pipes opened when the app starts its child process.
final class PreviewWorker {
    static final String MODE="--modorbit-preview-worker";
    static String encode(String text){return Base64.getEncoder().encodeToString(text.getBytes(UTF_8));}
    static String decode(String data){return new String(Base64.getDecoder().decode(data),UTF_8);}
    static void send(String text){System.out.println("MO521 "+text);System.out.flush();}
    static String identity(Target t){
        // Compare all fields of the freshly discovered target with the one
        // selected in the window. Do not trust a supplied destination path.
        return String.join(".",Arrays.stream(new Object[]{t.root(),t.name(),t.game(),t.loader(),t.build(),t.javaVersion(),
            t.mods(),t.hotbarRoot(),t.oneClientData(),t.clusterId(),t.issue(),t.installIssue()})
            .map(x->x==null?"-":encode(x.toString())).toList());
    }
    static String request(ModOrbit.Selection s,boolean updates){
        return (updates?"update":"preview")+" "+encode(s.target().root().toString())+" "+identity(s.target())+
            " "+encode(s.game())+" "+encode(s.build())+" "+encode(s.runtime())+" "+encode(String.join(",",s.categories()));
    }
    static ModOrbit.Selection selection(String[] fields)throws IOException{
        if(fields.length!=7)throw new IOException("Invalid preview request");
        var target=Target.open(Path.of(decode(fields[1])));
        if(!identity(target).equals(fields[2]))throw new IOException("Instance changed. Refresh and preview again.");
        String categories=decode(fields[6]);
        return new ModOrbit.Selection(target,decode(fields[3]),target.loader(),decode(fields[4]),decode(fields[5]),
            categories.isEmpty()?List.of():List.of(categories.split(",")));
    }
    private static void report(String status,Exception failure){
        var details=new StringWriter();
        failure.printStackTrace(new PrintWriter(details));
        send("trace "+encode(details.toString()));
        send(status+" "+encode(ModOrbit.message(failure)));
    }
    static void run()throws IOException{
        Thread.ofPlatform().daemon().name("ModOrbit heartbeat").start(()->{
            while(true){
                send("pulse");
                if(System.out.checkError())return;
                try{Thread.sleep(1000);}catch(InterruptedException stop){return;}
            }
        });
        Consumer<String> log=message->send("log "+encode(message));
        try(var input=new BufferedReader(new InputStreamReader(System.in,UTF_8));var engine=new PreviewEngine(log)){
            for(String line;(line=input.readLine())!=null;){
                try{
                    String[] fields=line.split(" ",-1);
                    switch(fields[0]){
                        case "ping" -> {
                            log.accept("Verifier running in "+System.getProperty("java.vm.info"));
                            send("done");
                        }
                        case "drop" -> engine.close();
                        case "preview","update" -> {
                            var summary=engine.prepare(selection(fields),fields[0].equals("update"));
                            if(summary==null)send("done");
                            else send("ready "+summary.count()+" "+encode(summary.details())+" "+encode(String.join(",",summary.projects())));
                        }
                        case "install" -> {
                            Exception stopped=null;
                            try{engine.install();}catch(IOException failure){stopped=failure;}
                            finally{engine.close();}
                            if(stopped==null)send("done");
                            else report("stopped",stopped);
                        }
                        default -> throw new IOException("Unknown preview request");
                    }
                }catch(Exception failure){
                    report("failed",failure);
                    return;
                }
            }
        }
    }
}
