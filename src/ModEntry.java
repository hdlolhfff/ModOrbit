import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Read-only mod inventory. A path used for inspection is never a write destination. */
final class ModEntry {
    private static final long MAX_INSTALLED = 512L << 20;
    record Stamp(Object key, long size, FileTime modified, FileTime created) {
        Stamp(BasicFileAttributes a) { this(a.fileKey(), a.size(), a.lastModifiedTime(), a.creationTime()); }
    }
    record Location(Stamp entry, Path rawLink, Path file, Stamp target, boolean protectedEntry) {}
    record State(Location location, String hash) {}
    record Read(State state, Installer.Mod mod) {}

    static BasicFileAttributes attrs(Path p) throws IOException {
        return Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
    }

    private static Path cacheJar(Path entry, Path raw, Path data) throws IOException {
        Path root = entry.getParent().getParent();
        if (data == null || !data.resolve("clusters").equals(root.getParent()) ||
            !entry.getParent().equals(root.resolve("mods")))
            throw new IOException("Linked JAR is outside a registered OneClient cluster");
        Path cache = data.resolve("metadata/packages/mods");
        Path file = entry.resolveSibling(raw).normalize();
        if (raw.isAbsolute() && !raw.equals(file))
            throw new IOException("Ambiguous absolute cache link");
        if (!file.startsWith(cache) || file.equals(cache) ||
            !file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
            throw new IOException("Link must point to a JAR inside this OneClient mod cache");
        Path parent = data;
        for (Path part : data.relativize(file.getParent())) {
            parent = parent.resolve(part);
            BasicFileAttributes a = attrs(parent);
            if (!a.isDirectory() || a.isOther() || a.isSymbolicLink() || !parent.toRealPath().equals(parent))
                throw new IOException("Redirected or invalid cache folder: " + parent);
        }
        // A relative target containing '..' must actually resolve to the approved file.
        BasicFileAttributes dest = attrs(file);
        if (!dest.isRegularFile() || dest.isOther() || dest.isSymbolicLink() ||
            !file.toRealPath().equals(file) || !entry.toRealPath().equals(file))
            throw new IOException("Chained, redirected or non-file cache link");
        return file;
    }

    private static Location locate(Path entry, Path data) throws IOException {
        BasicFileAttributes a = attrs(entry);
        Path link = a.isSymbolicLink() ? Files.readSymbolicLink(entry) : null;
        Path file = link == null ? entry : cacheJar(entry, link, data);
        BasicFileAttributes target = attrs(file);
        if (!target.isRegularFile() || target.isOther() || target.isSymbolicLink())
            throw new IOException("Expected a regular JAR or a direct OneClient cache link");
        if (target.size() > MAX_INSTALLED) throw new IOException("Existing JAR exceeds 512 MiB inspection limit");
        return new Location(new Stamp(a), link, file, new Stamp(target), link != null || !singleLink(file));
    }

    // If link count is unavailable, still inspect the file but never offer replacement.
    static boolean singleLink(Path path) {
        try {
            if (System.getProperty("os.name").startsWith("Windows")) return WindowsLinks.single(path);
            return ((Number)Files.getAttribute(path,"unix:nlink",NOFOLLOW_LINKS)).longValue()==1;
        } catch (IOException | RuntimeException | LinkageError ex) { return false; }
    }

    static Read read(Path entry, Path data, String loader, String game, boolean inspect) throws IOException {
        Path temp = null;
        try {
            Location loc = locate(entry, data);
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            // ZipFile only accepts a filename. Inspect an independent copy of the exact
            // bytes hashed via NOFOLLOW, never reopen a mutable link as a ZIP.
            if (inspect) temp = Files.createTempFile("modorbit-inspect-", ".jar");
            try (InputStream in = Files.newInputStream(loc.file(), NOFOLLOW_LINKS);
                 OutputStream out = temp == null ? OutputStream.nullOutputStream() :
                     Files.newOutputStream(temp, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                long remaining = loc.target().size();
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if ((remaining -= n) < 0) throw new IOException("JAR grew during inspection");
                    digest.update(buffer,0,n);
                    out.write(buffer,0,n);
                }
                if (remaining != 0) throw new IOException("JAR shrank during inspection");
            }
            if (!loc.equals(locate(entry,data))) throw new IOException("JAR or link changed during inspection");
            Installer.Mod mod = inspect ? Installer.inspect(temp,loader,game) : null;
            return new Read(new State(loc, HexFormat.of().formatHex(digest.digest())),mod);
        } catch (NoSuchFileException e) {
            throw new IOException("Missing mod or broken link: "+entry.getFileName()+". Repair it in the launcher and refresh.",e);
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            throw new IOException("Cannot check conflicts for "+entry.getFileName()+": "+e.getMessage(),e);
        } finally {
            if (temp != null) Files.deleteIfExists(temp);
        }
    }
}
