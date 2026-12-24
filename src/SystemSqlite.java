import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import static java.lang.foreign.ValueLayout.*;

// Use the operating system's SQLite library. Use a fixed read-only query and never open launcher data for writing.
final class SystemSqlite {
    private final SymbolLookup symbols;
    private final Linker linker = Linker.nativeLinker();

    private SystemSqlite(Arena arena) {
        String os = System.getProperty("os.name");
        Path library;
        if (os.startsWith("Mac")) library = Path.of("/usr/lib/libsqlite3.dylib");
        else if (os.startsWith("Windows")) library = Path.of(System.getenv("SystemRoot"), "System32", "winsqlite3.dll");
        else throw new UnsupportedOperationException("OneClient requires macOS or Windows");
        // macOS libraries in the dyld shared cache may lack a filesystem entry.
        symbols = SymbolLookup.libraryLookup(library.toString(), arena);
    }

    private MethodHandle command(String name, MemoryLayout... arguments) {
        return linker.downcallHandle(symbols.findOrThrow("sqlite3_" + name),
            FunctionDescriptor.of(JAVA_INT, arguments));
    }

    static List<List<String>> read(Path path, String query, int columns) throws IOException {
        // An immutable SQLite connection will neither lock the DB nor create sidecars.
        // It also skips WAL recovery, so refuse a database with outstanding journal data.
        checkJournal(path);
        var before = Files.readAttributes(path, BasicFileAttributes.class);
        try (Arena arena = Arena.ofConfined()) {
            var sqlite = new SystemSqlite(arena);
            var out = arena.allocate(ADDRESS);
            String uri = path.toUri().toASCIIString() + "?mode=ro&immutable=1";
            int opened = (int)sqlite.command("open_v2", ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
                .invoke(arena.allocateFrom(uri), out, 0x41, MemorySegment.NULL); // READONLY | URI
            var db = out.get(ADDRESS, 0);
            try {
                if (opened != 0) throw new IOException("Cannot open OneClient database (SQLite " + opened + ")");
                var result = sqlite.rows(arena, db, query, columns);
                checkJournal(path);
                var after = Files.readAttributes(path, BasicFileAttributes.class);
                if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime()) ||
                    !Objects.equals(before.fileKey(), after.fileKey()))
                    throw new IOException("OneClient database changed during discovery. Refresh after it finishes saving.");
                return result;
            } finally {
                if (!db.equals(MemorySegment.NULL)) sqlite.command("close", ADDRESS).invoke(db);
            }
        } catch (RuntimeException | LinkageError ex) {
            throw new IOException("System SQLite is unavailable: " + ex.getMessage(), ex);
        } catch (Throwable ex) {
            if (ex instanceof IOException io) throw io;
            if (ex instanceof Error error) throw error;
            throw new IOException("Cannot read OneClient database", ex);
        }
    }

    private static void checkJournal(Path path) throws IOException {
        for (String suffix : List.of("-wal", "-journal")) {
            Path file = path.resolveSibling(path.getFileName() + suffix);
            try {
                if (Files.size(file) > 0)
                    throw new IOException("Close OneClient so its database can finish saving, then refresh.");
            } catch (NoSuchFileException ignored) { }
        }
    }

    private List<List<String>> rows(Arena arena, MemorySegment db, String query, int columns)
        throws Throwable {
        var out = arena.allocate(ADDRESS);
        int prepared = (int)command("prepare_v2", ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
            .invoke(db, arena.allocateFrom(query), -1, out, MemorySegment.NULL);
        if (prepared != 0) throw new IOException("Unsupported OneClient database schema (SQLite " + prepared + ")");
        var statement = out.get(ADDRESS, 0);
        try {
            var step = command("step", ADDRESS);
            var column = linker.downcallHandle(symbols.findOrThrow("sqlite3_column_text"),
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));
            var length = command("column_bytes", ADDRESS, JAVA_INT);
            List<List<String>> rows = new ArrayList<>();
            int result;
            while ((result = (int)step.invoke(statement)) == 100) { // SQLITE_ROW
                List<String> row = new ArrayList<>();
                for (int index = 0; index < columns; index++) {
                    var value = (MemorySegment)column.invoke(statement, index);
                    row.add(value.equals(MemorySegment.NULL) ? "" :
                        value.reinterpret(1L + (int)length.invoke(statement, index)).getString(0));
                }
                rows.add(row);
            }
            if (result != 101) throw new IOException("Cannot read OneClient clusters (SQLite " + result + ")");
            return rows;
        } finally {
            command("finalize", ADDRESS).invoke(statement);
        }
    }
}
