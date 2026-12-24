import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class OneClient {
    static final String DATABASE = "user_data.db";
    static final String CLUSTERS = "clusters";
    static final String INSTANCE = ".instance.json";
    private static final String READY_STAGE = "3";
    private static final List<String> LOADERS = List.of("vanilla", "forge", "neoforge", "quilt", "fabric", "ornithe");
    private static final String QUERY = """
        SELECT c.id, c.name, c.folder_name, c.mc_version, c.mc_loader,
               c.mc_loader_version, c.stage, s.java_path, s.launch_args, s.launch_env,
               b.value, j.version, c.kind, s.game_args
        FROM clusters c
        LEFT JOIN setting_profiles s ON c.setting_profile_name = s.name
        LEFT JOIN cluster_flags b ON c.id = b.cluster_id AND b.key = 'bundle-java-override'
        LEFT JOIN java_versions j ON s.java_path = j.absolute_path
        ORDER BY c.name COLLATE NOCASE, c.id
        """;

    static Path config() {
        String os = System.getProperty("os.name");
        Path home = Path.of(System.getProperty("user.home"));
        Path standard, legacy;
        if (os.startsWith("Mac")) {
            Path support = home.resolve("Library/Application Support");
            standard = support.resolve("Polyfrost/OneClient");
            legacy = support.resolve("org.Polyfrost.OneClient");
        } else if (os.startsWith("Windows")) {
            standard = Path.of(System.getenv().getOrDefault("APPDATA", home.resolve("AppData/Roaming").toString()),
                "Polyfrost", "OneClient");
            legacy = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", home.resolve("AppData/Local").toString()),
                "Polyfrost", "OneClient", "data");
        } else return null;
        // OneClient retains the legacy ProjectDirs root only if it has settings.
        if (os.startsWith("Windows") && (isData(standard) || Files.isRegularFile(standard.resolve("settings.json"))))
            return standard;
        return Files.isRegularFile(legacy.resolve("settings.json")) ? legacy : standard;
    }

    static Path defaultData() throws IOException {
        Path config = config();
        if (config == null || !Files.isDirectory(config)) return null;
        Json value = settings(config).get("data_dir");
        if (value.value() != null && !(value.value() instanceof String))
            throw new IOException("Invalid OneClient data_dir setting.");
        String override = value.toString();
        if (override.isBlank()) return config;
        Path data;
        try { data = Path.of(override); }
        catch (InvalidPathException ex) { throw new IOException("Invalid OneClient data path.", ex); }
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
        return dir != null && Files.isRegularFile(dir.resolve(DATABASE), NOFOLLOW_LINKS)
            && Files.isDirectory(dir.resolve(CLUSTERS), NOFOLLOW_LINKS);
    }

    static List<Target> discover(Path data) throws IOException {
        data = data.toRealPath();
        Path clusters = data.resolve(CLUSTERS);
        if (!Files.isDirectory(clusters, NOFOLLOW_LINKS) || !clusters.toRealPath().equals(clusters))
            throw new IOException("Missing or redirected OneClient clusters directory: " + clusters);
        List<Target> targets = new ArrayList<>();
        List<List<String>> rows = List.of();
        Json global = new Json(null);
        String reason = "Folder has no matching OneClient registration.";
        try {
            if (!isData(data)) throw new IOException("OneClient registry missing or redirected.");
            Path config = config();
            Path current = defaultData();
            Path settingsDir = current != null && Files.isDirectory(current) && Files.isSameFile(current, data) ? config : data;
            global = settings(settingsDir).get("global_game_settings");
            rows = SystemSqlite.read(data.resolve(DATABASE), QUERY, 14);
        } catch (IOException | RuntimeException ex) {
            reason = "Cannot verify OneClient registration. " + ex.getMessage();
        }
        Set<Path> registered = new HashSet<>();
        for (var row : rows) {
            Path folder;
            try {
                Path component = Path.of(row.get(2));
                if (component.isAbsolute() || component.getRoot()!=null || component.getNameCount()!=1 ||
                    row.get(2).contains(":") || row.get(2).contains("\\")) continue;
                folder = clusters.resolve(component);
                if (row.get(2).isBlank() || !clusters.equals(folder.normalize().getParent()) ||
                    !folder.equals(folder.normalize())) continue;
            } catch (InvalidPathException ex) {
                continue;
            }
            registered.add(folder);
            targets.add(cluster(data, folder, row, global));
        }
        // Exports can be stale. They provide labels only, never install authority.
        try (var dirs = Files.list(clusters)) {
            for (Path dir : dirs.sorted().toList()) {
                if (registered.contains(dir) || !Files.isDirectory(dir, NOFOLLOW_LINKS)) continue;
                Path file = dir.resolve(INSTANCE);
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) continue;
                Json meta;
                try { meta = readJson(file); }
                catch (IOException ex) { meta = new Json(null); }
                String loader = meta.str("mc_loader").toLowerCase(Locale.ROOT);
                if (!LOADERS.contains(loader)) loader = "unknown";
                targets.add(new Target(dir, dir.getFileName().toString(), meta.str("mc_version"), loader,
                    meta.str("mc_loader_version"), "", null, null, data, "", reason, reason));
            }
        } catch (IOException ex) {
            if (targets.isEmpty()) throw ex;
        }
        if (targets.isEmpty()) throw new IOException((rows.isEmpty() && reason.startsWith("Cannot") ? reason+" " : "") +
            "No clusters found in " + clusters);
        targets.sort(Comparator.comparing((Target t) -> !t.issue().isBlank() || !t.installIssue().isBlank()));
        return targets;
    }

    private static Target cluster(Path data, Path folder, List<String> row, Json global) {
        String id = row.get(0), name = row.get(1), game = row.get(3);
        // A malformed record must not hide the other registered clusters.
        int loaderId = row.get(4).matches("[0-5]") ? Integer.parseInt(row.get(4)) : -1;
        String loader = loaderId >= 0 && loaderId < LOADERS.size() ? LOADERS.get(loaderId) : "unknown";
        String pin = row.get(5), build = pin, javaVersion = "", language = "", issue = "", installIssue = "";
        Path gameDir = null, mods = null;
        try {
            if (!id.matches("[0-9]+") || !Set.of("0","1","2").contains(row.get(12)))
                throw new IOException("Unknown OneClient cluster ID or directory layout.");
            if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw new IOException("Missing or linked cluster directory.");
            Path marker = folder.resolve(".dedicated_directory");
            boolean dedicated = Files.isRegularFile(marker, NOFOLLOW_LINKS);
            if (!dedicated && !Files.notExists(marker, NOFOLLOW_LINKS))
                throw new IOException("Cannot verify OneClient's dedicated directory marker.");
            if (!folder.toRealPath().equals(folder)) throw new IOException("OneClient cluster folder is redirected.");
            if (!Target.supportedCombination(game,loader))
                throw new IOException("Unsupported Minecraft / loader combination: " + game + " " + loader + ".");
            if (modOverride(row.get(8), row.get(9), row.get(13), global.str("launch_args"), global.str("launch_env"), global.str("game_args")))
                throw new IOException("OneClient launch settings override game or mod locations.");
            Profile profile = profile(data.resolve("metadata/versions"), game, loader, pin);
            build = profile.build();
            language = profile.languageBuild();
            gameDir = dedicated || !row.get(12).equals("0") ? folder : sharedGameDir(data, folder);
            Target.validateDirectory(gameDir, "OneClient game");
            if (!Files.isDirectory(gameDir, NOFOLLOW_LINKS))
                throw new IOException("The game folder recorded by OneClient is missing.");
            boolean redirects = loader.equals("fabric") && Target.validBuild(build) && usesClusterMods(build);
            if (!redirects && !gameDir.equals(folder))
                throw new IOException("OneClient swaps shared mods for this loader. Use an isolated or dedicated game folder.");
            Path modDir = (redirects ? folder : gameDir).resolve("mods");
            Target.validateMods(modDir);
            mods = modDir;
            javaVersion = gameJava(row, global, profile.javaVersion());
            if (!row.get(6).equals(READY_STAGE) || pin.isBlank())
                installIssue = "Finish setting up this cluster in OneClient and confirm the loader build before installing.";
        } catch (IOException | RuntimeException ex) {
            gameDir = null;
            mods = null;
            issue = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        }
        return new Target(folder, name, game, loader, build, javaVersion, mods, gameDir, data, id, issue, installIssue, language);
    }

    static Path sharedGameDir(Path data, Path folder) throws IOException {
        Path marker = folder.resolve(".shared_group");
        if (Files.notExists(marker, NOFOLLOW_LINKS)) return data.resolve(".minecraft");
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS) || Files.size(marker) > 4096)
            throw new IOException("Cannot verify the OneClient shared-folder marker.");
        String group = Files.readString(marker).strip();
        if (group.isEmpty() || group.equals(".") || group.equals("..") || group.matches(".*[/\\\\:].*"))
            throw new IOException("Invalid OneClient shared-folder name.");
        Target.validateDirectory(data.resolve("shared"), "OneClient shared");
        try { return data.resolve("shared").resolve(group); }
        catch (InvalidPathException ex) { throw new IOException("Invalid OneClient shared-folder name.", ex); }
    }

    private static boolean modOverride(String... settings) {
        for (String value : settings)
            if (value.contains("fabric.modsFolder") || value.contains("fabric.addMods") || value.contains("--gameDir") ||
                value.contains("fml.modFolders") || value.contains("fml.modsFolder")) return true;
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

    private static boolean standardArguments(Json profile) {
        Json args = profile.get("arguments");
        var game = args.get("game").list();
        for (int i=0; i<game.size(); i++) {
            String arg = game.get(i).toString();
            if (arg.equals("--gameDir")) {
                if (++i>=game.size() || !game.get(i).toString().equals("${game_directory}")) return false;
            } else if (modOverride(arg)) return false;
        }
        return !modOverride(args.get("jvm").toString(),
            profile.str("minecraftArguments").replace("--gameDir ${game_directory}", ""));
    }

    private record Profile(String build, String javaVersion,String languageBuild) {}

    private static Profile profile(Path versions, String game, String loader, String pin) throws IOException {
        if (!pin.isBlank() && !Target.loaderBuild(pin)) throw new IOException("Invalid OneClient loader build: " + pin);
        if (!Files.isDirectory(versions)) throw new IOException("OneClient has no cached launch profiles for this cluster.");
        String format=loader.equals("neoforge")?"neo":loader;
        List<Profile> matches = new ArrayList<>();
        try (var folders = Files.list(versions)) {
            for (Path folder : folders.filter(Files::isDirectory).toList()) {
                String id = folder.getFileName().toString();
                if (!id.startsWith(game + "-")) continue;
                String build = id.substring(game.length() + 1);
                if (!Target.loaderBuild(build) || (!pin.isBlank() && !pin.equals(build))) continue;
                Path file;
                try (var paths=Files.list(folder)) {
                    var candidates=paths.filter(Files::isRegularFile).filter(path->path.getFileName().toString()
                        .matches(java.util.regex.Pattern.quote(id+"."+format)+"(?:[.]v[0-9]+)?[.]json")).toList();
                    if(candidates.size()>1)throw new IOException("OneClient has multiple cached launch profiles for "+id+".");
                    if(candidates.isEmpty())continue;
                    file=candidates.getFirst();
                }
                Json profile = readJson(file);
                var libraries = profile.get("libraries").list();
                var names=libraries.stream().map(lib -> lib.str("name")).toList();
                Set<String> coordinates=switch(loader) {
                    case "fabric" -> Set.of("net.fabricmc:fabric-loader:" + build);
                    case "forge" -> Set.of("net.minecraftforge:forge:"+game+"-"+build);
                    case "neoforge" -> game.equals("1.20.1")?Set.of("net.neoforged:forge:"+game+"-"+build):
                        Set.of("net.neoforged:neoforge:"+build);
                    default -> Set.of();
                };
                if (!id.equals(profile.str("id")) || !"release".equals(profile.str("type")) ||
                    profile.str("mainClass").isBlank() ||
                    (loader.equals("fabric")&&!"net.fabricmc.loader.impl.launch.knot.KnotClient".equals(profile.str("mainClass"))) ||
                    names.stream().noneMatch(name->coordinates.stream().anyMatch(c->name.equals(c)||name.startsWith(c+":")||name.equals(c+"@jar"))) ||
                    !standardArguments(profile))
                    throw new IOException("OneClient launch profile conflicts with cluster metadata: " + id);
                matches.add(new Profile(build,profile.get("javaVersion").str("majorVersion"),
                    Target.languageVersion(loader,game,build,libraries)));
            }
        }
        if (matches.size() != 1)
            throw new IOException("OneClient has " + (matches.isEmpty() ? "no" : "multiple") +
                " matching cached " + loader + " launch profiles. Check this cluster in OneClient.");
        return matches.getFirst();
    }
}
