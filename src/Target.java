import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

record Target(Path root, String name, String game, String loader, String build, String javaVersion,
              Path mods, Path gameRoot, Path oneClientData, String clusterId, String issue, String installIssue, String languageBuild) {
    Target(Path root,String name,String game,String loader,String build,String javaVersion,Path mods,
           Path gameRoot,Path oneClientData,String clusterId,String issue,String installIssue) {
        this(root,name,game,loader,build,javaVersion,mods,gameRoot,oneClientData,clusterId,issue,installIssue,"");
    }

    static boolean supportedLoader(String loader) {
        return Set.of("fabric","forge","neoforge").contains(loader);
    }

    static boolean supportedCombination(String game,String loader) {
        return isSupportedGame(game) && supportedLoader(loader) &&
            (!loader.equals("neoforge") || Versions.parse(game).compareTo(Versions.parse("1.20.1")) >= 0);
    }

    static boolean loaderBuild(String value) {
        return value.matches("[0-9]{1,8}([.][0-9]{1,8}){1,3}(-[a-zA-Z0-9][a-zA-Z0-9.-]{0,30})?");
    }

    static String languageVersion(String loader,String game,String build,List<Json> libraries) throws IOException {
        if(loader.equals("fabric"))return "";
        if(loader.equals("forge"))return build;
        Set<String> versions=new HashSet<>();
        for (Json item:libraries) {
            String name=item.str("name");
            if(name.startsWith("net.neoforged.fancymodloader:loader:")) {
                String ver=name.split(":")[2].split("@",2)[0];
                if(!loaderBuild(ver))throw new IOException("Invalid NeoForge language-loader version.");
                versions.add(ver);
            }
        }
        if(versions.size()>1)throw new IOException("Conflicting NeoForge language-loader libraries.");
        return versions.stream().findFirst().orElse("");
    }

    public String toString(){
        String source = oneClientData != null ? "OneClient  /  " : loader.isBlank() ? "Manual  /  " : "Prism  /  ";
        return source + name + "    ·    " + game + " " + loader + (issue.isBlank() ? "" : "  (unavailable)");
    }

    boolean sharesGameRoot() {
        return oneClientData != null && gameRoot != null && !root.equals(gameRoot);
    }

    Path hotbarRoot() {
        return sharesGameRoot() ? null : gameRoot;
    }

    static boolean isSupportedGame(String game) {
        return game.matches("(1\\.(1[6-9]|[2-9][0-9])|2[6-9]\\.[0-9]+|[3-9][0-9]\\.[0-9]+)(\\.[0-9]+)?");
    }

    static boolean validBuild(String build) {
        return build.matches("[0-9]{1,8}([.][0-9]{1,8}){1,3}");
    }

    static void validateMods(Path mods) throws IOException {
        validateDirectory(mods, "Mods");
    }

    static void validateDirectory(Path folder, String label) throws IOException {
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) || !folder.toRealPath().equals(folder))
            throw new IOException(label + " folder is linked, redirected or invalid: " + folder);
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
        Path config = OneClient.config();
        if (config != null && Files.isDirectory(config) && Files.isSameFile(dir, config))
            return OneClient.discover(OneClient.defaultData());
        if (OneClient.isData(dir) || Files.isDirectory(dir.resolve("clusters")) &&
                Files.isRegularFile(dir.resolve("settings.json"))) return OneClient.discover(dir);
        Path parent = dir.getParent();
        if (parent != null && dir.endsWith(OneClient.CLUSTERS))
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
            if (Files.exists(parent.resolve(OneClient.DATABASE), NOFOLLOW_LINKS) ||
                (Files.isDirectory(parent.resolve(OneClient.CLUSTERS)) &&
                 Files.exists(parent.resolve("settings.json"), NOFOLLOW_LINKS)))
                throw new IOException("Cannot verify OneClient registration. Browse to its data directory.");
            if (Files.exists(parent.resolve(OneClient.INSTANCE), NOFOLLOW_LINKS) &&
                parent.getParent() != null && parent.getParent().endsWith(OneClient.CLUSTERS) &&
                !OneClient.isData(parent.getParent().getParent()))
                throw new IOException("OneClient cluster metadata requires its launcher database.");
        }
        if(Files.exists(dir.getParent().resolve("mmc-pack.json"))){
            if(!(dir.endsWith("minecraft")||dir.endsWith(".minecraft")))throw new IOException("Select the instance root");
            dir=dir.getParent();
        }
        String game="",loader="",build="",javaVersion="",language="",name=dir.getFileName().toString();
        if(Files.exists(dir.resolve("mmc-pack.json"))){
            Json loaderComponent=new Json(null);
            String loaderUid="";
            for(Json c:Json.parse(Files.readString(dir.resolve("mmc-pack.json"))).get("components").list()){
                String uid=c.str("uid");
                if(uid.equals("net.minecraft")){
                    if(!game.isBlank())throw new IOException("Ambiguous game");
                    game=c.str("version");
                }
                if(LOADERS.containsKey(uid)){
                    if(!loader.isBlank())throw new IOException("Ambiguous loaders");
                    loader=LOADERS.get(uid);build=c.str("version");loaderComponent=c;loaderUid=uid;
                }
            }
            if(!supportedCombination(game,loader)||!loaderBuild(build))
                throw new IOException("Unsupported or missing Minecraft / loader combination.");
            List<Json> libraries=new ArrayList<>();
            if(!loader.equals("fabric")){
                Path patch=dir.resolve("patches").resolve(loaderUid+".json");
                Path installation=dir.getParent().getParent();
                Path cached=installation==null?patch:installation.resolve("meta").resolve(loaderUid).resolve(build+".json");
                Path file=Files.isRegularFile(patch)?patch:cached;
                Json details=new Json(null);
                if(Files.isRegularFile(file)){
                    details=Json.parse(Files.readString(file));
                    if(!build.equals(details.str("version"))||!loaderUid.equals(details.str("uid")))
                        throw new IOException("Prism's loader metadata has a different component or build.");
                    libraries.addAll(details.get("libraries").list());
                    libraries.addAll(details.get("+libraries").list());
                }
                List<Json> requirements=new ArrayList<>();
                requirements.addAll(loaderComponent.get("cachedRequires").list());
                requirements.addAll(loaderComponent.get("requires").list());
                requirements.addAll(details.get("requires").list());
                final String selectedGame=game;
                var exact= requirements.stream().filter(v->v.str("uid").equals("net.minecraft")&&!v.str("equals").isBlank()).toList();
                if(exact.isEmpty()||exact.stream().anyMatch(v->!selectedGame.equals(v.str("equals"))))
                    throw new IOException("Prism metadata does not verify this "+loader+" build for Minecraft "+game+".");
            }
            language=languageVersion(loader,game,build,libraries);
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
        return new Target(dir,name,game,loader,build,javaVersion,mods,dir,null,"","","",language);
    }

    void revalidate() throws IOException {
        if (!issue.isBlank()) throw new IOException(issue);
        if (!equals(open(root))) throw new IOException("Instance changed. Refresh or browse again.");
        if (!loader.isEmpty() && !supportedCombination(game,loader)) throw new IOException("Unsupported Minecraft / loader combination.");
    }
}
