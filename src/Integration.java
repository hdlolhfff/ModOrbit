import java.nio.file.*;
import java.util.*;
class Integration extends Installer{
    Integration(Path root,String game)throws Exception{super(root,game,"fabric",System.out::println);}
    public static void main(String[] args)throws Exception{
        Map<String,String> cache=new HashMap<>();
        for(String arg:args){
            boolean fps=arg.equals("FPS");
            String v=fps?"1.20":arg;
            Path target=Files.createTempDirectory("orbit-live-").toRealPath();
            Files.createDirectory(target.resolve("mods"));
            try(var app=new Integration(target,v)){
                app.cache=cache;app.verifyGame();
                app.loaderVersion="0.20.1";app.javaVersion="25.0.1";
                if(v.equals("1.21.11"))app.javaVersion="21";
                if(v.equals("1.20.1"))app.javaVersion="17";
                if(fps){app.loaderVersion="0.16.14";app.javaVersion="17.0.10";}
                for(Json m:inventory())if(!fps||m.str("category").equals("FPS"))app.add(id(m),"");
                app.prepare();
                System.out.println(arg+" verified "+app.files.size()+" skipped "+app.failed.size());
                app.failed.forEach((id,s)->System.out.println("SKIP "+id+" "+s));
                if(fps&&!app.files.containsKey("AANobbMI"))throw new AssertionError("Missing Sodium");
                app.install();
                for(var f:app.files.values()){
                    System.out.println("ARTIFACT "+f.id()+" "+f.version()+" "+f.name());
                    Path p=app.mods.resolve(f.name());
                    if(!digest(Files.readAllBytes(p),f.hash().length()).equals(f.hash()))throw new AssertionError();
                    Files.delete(p);
                }
                Files.deleteIfExists(app.mods);
            }finally{Files.delete(target);}
        }
    }
}
