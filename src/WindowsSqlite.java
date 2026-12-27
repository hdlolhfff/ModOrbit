import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.*;
import java.util.*;
import static java.lang.foreign.ValueLayout.*;

// Windows and macOS provide SQLite. Use a fixed read-only query and never open launcher data for writing.
final class WindowsSqlite {
    private final SymbolLookup symbols;
    private final Linker linker = Linker.nativeLinker();

    WindowsSqlite(Arena arena) {
        String os = System.getProperty("os.name");
        if (os.startsWith("Mac")) {
            symbols = SymbolLookup.libraryLookup("/usr/lib/libsqlite3.dylib", arena);
            return;
        }
        if (!os.startsWith("Windows")) throw new UnsupportedOperationException("OneClient discovery requires macOS or Windows.");
        Path dll = Path.of(System.getenv("SystemRoot"), "System32", "winsqlite3.dll");
        symbols = SymbolLookup.libraryLookup(dll, arena);
    }

    MethodHandle command(String name, MemoryLayout... arguments) {
        return linker.downcallHandle(symbols.findOrThrow("sqlite3_" + name),
            FunctionDescriptor.of(JAVA_INT, arguments));
    }

    static List<List<String>> read(Path path, String query, int columns) throws IOException {
        return read(path,query,columns,OneClientSnapshot::requireClosed);
    }

    static List<List<String>> read(Path path,String query,int columns,OneClientSnapshot.Guard guard) throws IOException {
        return OneClientSnapshot.query(path.toAbsolutePath(),guard,bytes->immutable(bytes,query,columns));
    }

    // Discovery, previews and revalidation use read-only snapshots. Each attempt
    // takes an independent, stability-checked image. Never open the live DB in SQLite.
    static List<List<String>> preview(Path path,String query,int columns)throws IOException{
        return stableRead(path,bytes->immutable(bytes,query,columns));
    }

    // Retry only a read. Each attempt builds a new private image and checks
    // the live files again after the query. Never replay an install or reuse
    // a registration or ownership result across a database change.
    static <T> T stableRead(Path path,OneClientSnapshot.Query<T> query)throws IOException{
        OneClientSnapshot.Guard active=()->{
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
        };
        long start=System.nanoTime();
        boolean background=!java.awt.EventQueue.isDispatchThread();
        for(int attempt=1;;attempt++){
            try{return OneClientSnapshot.current(path.toAbsolutePath(),active,query);}
            catch(java.io.InterruptedIOException cancelled){throw cancelled;}
            catch(IOException failure){
                boolean changed=failure instanceof OneClientSnapshot.Changed;
                if(attempt>=3&&(!changed||!background||attempt>=10||System.nanoTime()-start>=4_000_000_000L)){
                    String reason=changed?"OneClient keeps changing its database. Quit OneClient and preview again.":
                        "OneClient snapshot unavailable. "+failure.getMessage();
                    throw new IOException(reason,failure);
                }
                if(attempt==3)Diagnostics.info("Waiting for a stable OneClient database snapshot");
                try{Thread.sleep(Math.min(400L,60L*attempt));}
                catch(InterruptedException interrupted){
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException();
                }
            }
        }
    }

    private static List<List<String>> immutable(byte[] bytes,String query,int columns) throws IOException {
        if(bytes.length<100||!((bytes[18]==1&&bytes[19]==1)||(bytes[18]==2&&bytes[19]==2)))
            throw new IOException("Invalid SQLite image");
        try(Arena arena=Arena.ofConfined()){
            var sqlite=new WindowsSqlite(arena);
            var out=arena.allocate(ADDRESS);
            int opened=(int)sqlite.command("open_v2",ADDRESS,ADDRESS,JAVA_INT,ADDRESS)
                .invoke(arena.allocateFrom(":memory:"),out,6,MemorySegment.NULL);
            var db=out.get(ADDRESS,0);
            try{
                if(opened!=0)throw new IOException("Cannot open private SQLite connection");
                var image=arena.allocateFrom(JAVA_BYTE,bytes);
                // sqlite3_deserialize requires rollback format even after WAL replay.
                image.set(JAVA_BYTE,18,(byte)1);
                image.set(JAVA_BYTE,19,(byte)1);
                int rc=(int)sqlite.command("deserialize",ADDRESS,ADDRESS,ADDRESS,JAVA_LONG,JAVA_LONG,JAVA_INT)
                    .invoke(db,arena.allocateFrom("main"),image,image.byteSize(),image.byteSize(),4); // READONLY
                if(rc!=0)throw new IOException("Cannot deserialize private SQLite image: "+rc);
                sqlite.rows(arena,db,"PRAGMA temp_store=MEMORY",0);
                sqlite.rows(arena,db,"PRAGMA query_only=ON",0);
                try{
                    if(!sqlite.rows(arena,db,"PRAGMA integrity_check(1)",1).equals(List.of(List.of("ok"))))
                        throw new IOException("SQLite reported an inconsistent image");
                }catch(IOException e){throw new IOException("OneClient snapshot failed SQLite integrity check",e);}
                return sqlite.rows(arena,db,query,columns);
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

    List<List<String>> rows(Arena arena, MemorySegment db, String query, int columns)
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
