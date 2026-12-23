import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

record Target(Path root, String name, String game, String loader, String build, String javaVersion,
              Path mods, Path hotbarRoot, Path oneClientData, String clusterId, String issue, String installIssue) {
    public String toString(){
        String source = oneClientData == null ? "" : "OneClient  /  ";
        return source + name + "    ·    " + game + " " + loader + (issue.isBlank() ? "" : "  (unavailable)");
    }

    static boolean isSupportedGame(String game) {
        return game.matches("(1\\.(1[6-9]|[2-9][0-9])|2[6-9]\\.[0-9]+|[3-9][0-9]\\.[0-9]+)(\\.[0-9]+)?");
    }

    static boolean validBuild(String build) {
        return build.matches("[0-9]{1,8}([.][0-9]{1,8}){1,3}");
    }

    static void validateMods(Path mods) throws IOException {
        if (Files.notExists(mods, NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(mods, NOFOLLOW_LINKS) || !mods.toRealPath().equals(mods))
            throw new IOException("Mods folder is linked, redirected or invalid: " + mods);
    }

    static final Map<String,String> LOADERS=Map.of("net.fabricmc.fabric-loader","fabric","net.minecraftforge","forge","net.neoforged","neoforge");
    static Path prism(){
        Path home=Path.of(System.getProperty("user.home"));
        String os=System.getProperty("os.name");
        if(os.startsWith("Windows"))return Path.of(System.getenv().getOrDefault("APPDATA",home.resolve("AppData/Roaming").toString()),"PrismLauncher");
        if(os.startsWith("Mac"))return home.resolve("Library/Application Support/PrismLauncher");
        return Path.of(System.getenv().getOrDefault("XDG_DATA_HOME",home.resolve(".local/share").toString()),"PrismLauncher");
    }

    static List<Target> findPrism(){
        List<Target> found=new ArrayList<>();
        for(Path base:List.of(prism(),Path.of(System.getProperty("user.home"),".var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"))){
            try(var dirs=Files.list(base.resolve("instances"))){
                for(Path dir:dirs.sorted().toList())if(Files.isRegularFile(dir.resolve("mmc-pack.json")))
                    try{found.add(open(dir));}catch(IOException | RuntimeException ignored){}
            }catch(IOException ignored){}
        }
        return found;
    }

    static List<Target> browse(Path selected) throws IOException {
        Path chosen = selected.toAbsolutePath().normalize();
        Path dir = chosen.toRealPath();
        if (!chosen.equals(dir)) throw new IOException("Browse to the actual directory instead of a redirected folder.");
        if (OneClient.isData(dir)) return OneClient.discover(dir);
        Path parent = dir.getParent();
        if (parent != null && dir.endsWith(OneClient.CLUSTERS) && OneClient.isData(parent))
            return OneClient.discover(parent);
        return List.of(open(dir));
    }

    static Target open(Path dir)throws IOException{
        dir=dir.toRealPath();
        if(dir.getFileName()==null||dir.getFileName().toString().equalsIgnoreCase("mods")||!Files.isDirectory(dir))
            throw new IOException("Select the instance or game root");
        for (Path parent = dir; parent != null; parent = parent.getParent()) {
            if (OneClient.isData(parent)) {
                final Path cluster = dir;
                if (parent.resolve(OneClient.CLUSTERS).equals(dir.getParent()))
                    return OneClient.discover(parent).stream().filter(t -> t.root.equals(cluster)).findFirst()
                        .orElseThrow(() -> new IOException("This folder is not a registered OneClient cluster."));
                throw new IOException("Select a registered OneClient cluster, its clusters folder or its data folder.");
            }
            if (Files.exists(parent.resolve(OneClient.INSTANCE), NOFOLLOW_LINKS) &&
                parent.getParent() != null && parent.getParent().endsWith(OneClient.CLUSTERS) &&
                !OneClient.isData(parent.getParent().getParent()))
                throw new IOException("OneClient cluster metadata requires its launcher database.");
        }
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
        Path mods = dir.resolve("mods");
        validateMods(mods);
        return new Target(dir,name,game,loader,build,javaVersion,mods,dir,null,"","","");
    }

    void revalidate() throws IOException {
        if (!issue.isBlank()) throw new IOException(issue);
        if (!equals(open(root))) throw new IOException("Instance changed. Refresh or browse again.");
        if (!loader.isEmpty() && !loader.equals("fabric")) throw new IOException("Only Fabric is supported.");
    }
}
