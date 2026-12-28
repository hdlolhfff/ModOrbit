import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class OneClient {
    static final String DATABASE = "user_data.db";
    static final String CLUSTERS = "clusters";
    static final String INSTANCE = ".instance.json";
    private static final String READY_STAGE = "3";
    static final List<String> LOADERS = List.of("vanilla", "forge", "neoforge", "quilt", "fabric", "ornithe");
    private static final String QUERY = """
        SELECT c.id, c.name, c.folder_name, c.mc_version, c.mc_loader,
               c.mc_loader_version, c.stage, s.java_path, s.launch_args, s.launch_env,
               b.value, j.version
        FROM clusters c
        LEFT JOIN setting_profiles s ON c.setting_profile_name = s.name
        LEFT JOIN cluster_flags b ON c.id = b.cluster_id AND b.key = 'bundle-java-override'
        LEFT JOIN java_versions j ON s.java_path = j.absolute_path
        ORDER BY c.name COLLATE NOCASE, c.id
        """;

    static Path config() {
        return config(System.getProperty("os.name"), Path.of(System.getProperty("user.home")), System.getenv("APPDATA"));
    }

    static Path config(String os, Path home, String roaming) {
        if (os.startsWith("Mac")) return home.resolve("Library/Application Support/Polyfrost/OneClient");
        if (!os.startsWith("Windows")) return null;
        Path base = roaming == null || roaming.isBlank() ? home.resolve("AppData/Roaming") : Path.of(roaming);
        return base.resolve("Polyfrost/OneClient");
    }

    static Path defaultData() throws IOException {
        Path config = config();
        if (config == null || !Files.isDirectory(config)) return null;
        String override = settings(config).str("data_dir");
        if (override.isBlank()) return config;
        Path data = Path.of(override);
        if (!data.isAbsolute()) throw new IOException("Invalid OneClient data directory in settings.");
        return data;
    }

    private static Json settings(Path dir) throws IOException {
        Path file = dir.resolve("settings.json");
        return Files.notExists(file) ? new Json(null) : readJson(file);
    }

    private static Json readJson(Path file) throws IOException {
        try {
            return Json.parse(Files.readString(file));
        } catch (RuntimeException ex) {
            throw new IOException("Invalid OneClient metadata: " + file, ex);
        }
    }

    static boolean isData(Path dir) {
        return Files.isRegularFile(dir.resolve(DATABASE)) && Files.isDirectory(dir.resolve(CLUSTERS));
    }

    static List<List<String>> registrationRows(Path data)throws IOException{
        return WindowsSqlite.preview(data.resolve(DATABASE),QUERY,12);
    }

    static List<Target> discover(Path data) throws IOException {
        return discover(data,null);
    }

    // Revalidation still reads current registrations, but only needs the
    // selected cluster's profile, directory checks and Java configuration.
    static List<Target> discover(Path data,Path selected) throws IOException {
        data = data.toRealPath();
        if (!isData(data)) throw new IOException("Choose a OneClient data folder containing its database and clusters.");
        Path config = config();
        Path settingsDir = data;
        if (config != null && Files.isDirectory(config)) {
            Path current = defaultData();
            if (current != null && Files.isDirectory(current) && data.equals(current.toRealPath()))
                settingsDir = config;
        }
        Json settings = settings(settingsDir);
        Json global = settings.get("global_game_settings");
        Path clusters = data.resolve(CLUSTERS);
        if (!clusters.toRealPath().equals(clusters)) throw new IOException("OneClient clusters folder is redirected.");
        List<Target> targets = new ArrayList<>();
        for (var row : WindowsSqlite.preview(data.resolve(DATABASE), QUERY, 12)) {
            Path folder;
            try {
                folder = clusters.resolve(row.get(2));
                if (row.get(2).isBlank() || !clusters.equals(folder.normalize().getParent()) ||
                    !folder.equals(folder.normalize())) continue;
            } catch (InvalidPathException ex) {
                continue;
            }
            if(selected==null||folder.equals(selected))targets.add(cluster(data, folder, row, global));
        }
        return targets;
    }

    private static Target cluster(Path data, Path folder, List<String> row, Json global) {
        String id = row.get(0), name = row.get(1), game = row.get(3);
        int loaderId = Integer.parseInt(row.get(4));
        String loader = loaderId >= 0 && loaderId < LOADERS.size() ? LOADERS.get(loaderId) : "unknown";
        String pin = row.get(5), build = pin, javaVersion = "", issue = "", installIssue = "";
        Path gameDir = null, mods = null;
        boolean dedicated = Files.isRegularFile(folder.resolve(".dedicated_directory"), NOFOLLOW_LINKS);
        try {
            if (!folder.toRealPath().equals(folder)) throw new IOException("OneClient cluster folder is redirected.");
            if (!Target.isSupportedGame(game)) throw new IOException("Unsupported Minecraft release: " + game);
            if (modOverride(row.get(8), row.get(9), global.str("launch_args"), global.str("launch_env")))
                throw new IOException("OneClient launch settings override mod locations.");
            if(!loader.equals("fabric")){
                if(!row.get(6).equals(READY_STAGE))throw new IOException("Finish setting up this pack in OneClient.");
                if(loader.equals("unknown"))loader="loader-"+loaderId;
                String reason=!Target.supportedLoader(loader)?"Settings and hotbar only for this loader.":
                    !Target.buildMatches(loader,pin)?"Confirm a loader version in OneClient for mod installation.":
                    !dedicated&&!Files.isRegularFile(folder.resolve(".oneclient-mods.json"),NOFOLLOW_LINKS)?
                        "No confirmed OneClient mod directory. Settings and hotbar imports are available.":"";
                return new Target(folder,name,game,loader,pin,row.get(11),folder.resolve("mods"),
                    dedicated?folder:null,data,id,"",reason);
            }
            Profile profile = profile(data.resolve("metadata/versions"), game, pin);
            build = profile.build();
            Path modDir = folder.resolve("mods");
            if (!Target.validBuild(build)) throw new IOException("Unsupported Fabric build: " + build);
            if (!usesClusterMods(build)) throw new IOException("Fabric builds below 0.15 use OneClient's managed mods layout.");
            Target.validateMods(modDir);
            mods = modDir;
            gameDir = dedicated ? folder : null;
            javaVersion = gameJava(row, global, profile.javaVersion());
            if (!row.get(6).equals(READY_STAGE) || pin.isBlank())
                installIssue = "Finish setting up this cluster in OneClient and confirm a Fabric build before installing.";
        } catch (IOException | RuntimeException ex) {
            issue = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        }
        return new Target(folder, name, game, loader, build, javaVersion, mods, gameDir, data, id, issue, installIssue);
    }

    private static boolean modOverride(String... settings) {
        for (String value : settings)
            if (value.contains("fabric.modsFolder") || value.contains("fabric.addMods")) return true;
        return false;
    }

    static boolean usesClusterMods(String version) {
        String[] parts = version.split("[.]");
        return Integer.parseInt(parts[0]) > 0 || Integer.parseInt(parts[1]) >= 15;
    }

    private static String gameJava(List<String> row, Json global, String required) throws IOException {
        String exe = row.get(7).isBlank() ? global.str("java_path") : row.get(7);
        if (exe.isBlank()) return row.get(10).isBlank() ? required : row.get(10);
        Path java = Path.of(exe);
        if (!java.isAbsolute() || !Files.isRegularFile(java))
            throw new IOException("The Java executable configured in OneClient is unavailable.");
        if (!row.get(11).isBlank()) return row.get(11);
        Path release = java.getParent().getParent().resolve("release");
        if (Files.isRegularFile(release)) {
            for (String line : Files.readAllLines(release))
                if (line.startsWith("JAVA_VERSION=")) return line.substring(13).replace("\"", "");
        }
        return "";
    }

    private record Profile(String build, String javaVersion) {}

    private static Profile profile(Path versions, String game, String pin) throws IOException {
        if (!pin.isBlank() && !Target.validBuild(pin)) throw new IOException("Invalid OneClient Fabric build: " + pin);
        if (!Files.isDirectory(versions)) throw new IOException("OneClient has no cached launch profiles for this cluster.");
        List<Profile> matches = new ArrayList<>();
        try (var folders = Files.list(versions)) {
            for (Path folder : folders.filter(Files::isDirectory).toList()) {
                String id = folder.getFileName().toString();
                if (!id.startsWith(game + "-")) continue;
                String build = id.substring(game.length() + 1);
                if (!Target.validBuild(build) || (!pin.isBlank() && !pin.equals(build))) continue;
                Path file = folder.resolve(id + ".fabric.json");
                if (!Files.isRegularFile(file)) continue;
                Json profile = readJson(file);
                var libraries = profile.get("libraries").list().stream().map(lib -> lib.str("name"))
                    .filter(lib -> lib.startsWith("net.fabricmc:fabric-loader:")).toList();
                if (!id.equals(profile.str("id")) || !"release".equals(profile.str("type")) ||
                    !"net.fabricmc.loader.impl.launch.knot.KnotClient".equals(profile.str("mainClass")) ||
                    !libraries.equals(List.of("net.fabricmc:fabric-loader:" + build)) ||
                    profile.get("arguments").toString().contains("fabric.modsFolder") ||
                    profile.get("arguments").toString().contains("fabric.addMods"))
                    throw new IOException("OneClient Fabric launch profile conflicts with cluster metadata: " + id);
                matches.add(new Profile(build, profile.get("javaVersion").str("majorVersion")));
            }
        }
        if (matches.size() != 1)
            throw new IOException("OneClient has " + (matches.isEmpty() ? "no" : "multiple") +
                " matching cached Fabric launch profiles. Check this cluster in OneClient.");
        return matches.getFirst();
    }
}
