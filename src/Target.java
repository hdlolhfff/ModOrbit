import java.nio.file.*;
import java.util.*;
import java.io.*;

record Target(Path root,String name,String game,String loader,String build,String javaVersion){
    public String toString(){return name+"    "+game+"  "+loader+"    ·    "+root;}
    static final Map<String,String> LOADERS=Map.of("net.fabricmc.fabric-loader","fabric","net.minecraftforge","forge","net.neoforged","neoforge");
    static Path prism(){
        Path home=Path.of(System.getProperty("user.home"));
        String os=System.getProperty("os.name");
        if(os.startsWith("Windows"))return Path.of(System.getenv("APPDATA"),"PrismLauncher");
        if(os.startsWith("Mac"))return home.resolve("Library/Application Support/PrismLauncher");
        return Path.of(System.getenv().getOrDefault("XDG_DATA_HOME",home.resolve(".local/share").toString()),"PrismLauncher");
    }
    static List<Target> find(){
        List<Target> found=new ArrayList<>();
        for(Path base:List.of(prism(),Path.of(System.getProperty("user.home"),".var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"))){
            try(var dirs=Files.list(base.resolve("instances"))){
                for(Path dir:dirs.toList())if(Files.isRegularFile(dir.resolve("mmc-pack.json")))
                    try{found.add(open(dir));}catch(Exception ignored){}
            }catch(IOException ignored){}
        }
        return found;
    }
    static Target open(Path dir)throws IOException{
        dir=dir.toRealPath();
        if(dir.getFileName()==null||dir.endsWith("mods"))throw new IOException("Select the instance or game root");
        if(Files.exists(dir.getParent().resolve("mmc-pack.json"))){
            if(!(dir.endsWith("minecraft")||dir.endsWith(".minecraft")))throw new IOException("Select the instance root");
            dir=dir.getParent();
        }
        String game="",loader="",build="",javaVersion="",name=dir.getFileName().toString();
        if(Files.exists(dir.resolve("mmc-pack.json"))){
            for(Json c:Json.parse(Files.readString(dir.resolve("mmc-pack.json"))).get("components").list()){
                String uid=c.str("uid");
                if(uid.equals("net.minecraft")){
                    if(!game.isBlank())throw new IOException("Ambiguous game");
                    game=c.str("version");
                }
                if(LOADERS.containsKey(uid)){
                    if(!loader.isBlank())throw new IOException("Ambiguous loaders");
                    loader=LOADERS.get(uid);build=c.str("version");
                }
            }
            if(game.isBlank()||loader.isBlank())throw new IOException("Unsupported or missing game / loader");
            for(String line:Files.readAllLines(dir.resolve("instance.cfg"))){
                if(line.startsWith("name="))name=line.substring(5);
                if(line.startsWith("JavaVersion="))javaVersion=line.substring(12);
            }
            Path a=dir.resolve("minecraft"),b=dir.resolve(".minecraft");
            if(Files.isDirectory(a)==Files.isDirectory(b))throw new IOException("Ambiguous or missing game directory");
            dir=(Files.isDirectory(a)?a:b).toRealPath();
        }
        return new Target(dir,name,game,loader,build,javaVersion);
    }
    void writable()throws IOException{
        Path src=prism().resolve("instances/hacks");
        if(name.equalsIgnoreCase("hacks")||root.startsWith(src)||Files.exists(src)&&root.startsWith(src.toRealPath()))
            throw new IOException("Source hacks is read-only");
    }
}
