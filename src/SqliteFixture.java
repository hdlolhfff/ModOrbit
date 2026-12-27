import java.io.*;
import java.lang.foreign.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static java.lang.foreign.ValueLayout.*;

// Test only. Let SQLite itself write the fixture and supply the expected rows.
// The writer has no caller-supplied database name and only opens a fresh, private test file.
final class SqliteFixture {
    private static final String QUERY="SELECT id, name, length(payload) FROM clusters ORDER BY id";
    static void run(Path home)throws Exception{
        Path temp=Files.createTempDirectory(home,"sqlite-oracle-");
        Path source=Files.createFile(temp.resolve("writer.db"));
        Path db=temp.resolve("reader.db");
        try(Arena a=Arena.ofConfined()){
            var sql=new WindowsSqlite(a);
            var out=a.allocate(ADDRESS);
            int rc=(int)sql.command("open_v2",ADDRESS,ADDRESS,JAVA_INT,ADDRESS)
                .invoke(a.allocateFrom(source.toString()),out,2,MemorySegment.NULL);
            var writer=out.get(ADDRESS,0);
            try{
                Tests.check(rc==0,"open disposable SQLite writer");
                sql.rows(a,writer,"PRAGMA page_size=4096",0);
                Tests.check(sql.rows(a,writer,"PRAGMA journal_mode=WAL",1).equals(List.of(List.of("wal"))),"native WAL mode");
                sql.rows(a,writer,"PRAGMA wal_autocheckpoint=0",1);
                sql.rows(a,writer,"CREATE TABLE clusters(id INTEGER PRIMARY KEY,name TEXT,payload BLOB)",0);
                sql.rows(a,writer,"INSERT INTO clusters VALUES(8,'first',zeroblob(80000))",0);
                sql.rows(a,writer,"INSERT INTO clusters VALUES(9,'second',zeroblob(12000))",0);
                byte[] previous=capture(a,sql,writer,source,db);
                // Reset only this newly generated test writer. SQLite may truncate
                // the old generation, so retain its actual frames for the reader.
                var status=sql.rows(a,writer,"PRAGMA wal_checkpoint(RESTART)",3).getFirst();
                Tests.check(status.getFirst().equals("0")&&status.get(1).equals(status.get(2)),"fixture reset");
                sql.rows(a,writer,"UPDATE clusters SET name='newrow' WHERE id=9",0);
                byte[] reset=capture(a,sql,writer,source,db);
                var frames=ByteBuffer.wrap(reset);
                int stride=24+frames.getInt(8);
                var old=ByteBuffer.wrap(previous);
                Tests.check(old.getInt(8)==frames.getInt(8)&&frames.getInt(16)==old.getInt(16)+1,
                    "SQLite started a new WAL generation");
                int end=32;
                while(end+stride<=reset.length&&frames.getLong(end+8)==frames.getLong(16))end+=stride;
                Tests.check(end>32&&end<previous.length,"shorter committed WAL generation");
                // Compare both legal layouts with the live synthetic writer. Never
                // rewrite frame salts, checksums, or the writer's own database.
                Path readerWal=db.resolveSibling("reader.db-wal");
                var expected=sql.rows(a,writer,QUERY,3);
                Tests.check(expected.getLast().get(1).equals("newrow"),"reset changed a row");
                byte[] retained=previous.clone();
                System.arraycopy(reset,0,retained,0,end);
                for(byte[] layout:List.of(Arrays.copyOf(reset,end),retained,Arrays.copyOf(retained,end+stride-1))){
                    Files.write(readerWal,layout);
                    Tests.check(WindowsSqlite.read(db,QUERY,3,()->{}).equals(expected)&&
                        Arrays.equals(layout,Files.readAllBytes(readerWal)),"reset with and without stale frames");
                }
                Files.write(readerWal,Arrays.copyOf(retained,end+15));
                OneClientTests.reject(()->WindowsSqlite.read(db,QUERY,3,()->{}),"Invalid or incomplete OneClient WAL");
                System.out.println("SQLite reset: "+((end-32)/stride)+" current, "+
                    ((previous.length-end)/stride)+" previous frames tested");
                sql.rows(a,writer,"DELETE FROM clusters WHERE id=8",0);
                sql.rows(a,writer,"VACUUM",0);
                capture(a,sql,writer,source,db);
                Tests.check(OneClientSnapshot.query(db,()->{},image->image.length)<Files.size(db),"database shrink");
            }finally{
                if(!writer.equals(MemorySegment.NULL))sql.command("close",ADDRESS).invoke(writer);
            }
            // Corrupt the schema leaf on a standalone fixture. Require native rejection.
            byte[] broken=Files.readAllBytes(source);
            broken[100]=0;
            Files.delete(db.resolveSibling("reader.db-wal"));
            Files.write(db,broken);
            OneClientTests.reject(()->WindowsSqlite.read(db,QUERY,3,()->{}),"integrity check");
        }catch(Throwable e){
            if(e instanceof Error error)throw error;
            if(e instanceof Exception ex)throw ex;
            throw new AssertionError(e);
        }
    }

    private static byte[] capture(Arena a,WindowsSqlite sql,MemorySegment writer,Path source,Path db)throws Throwable{
        byte[] original=Files.readAllBytes(source),log=Files.readAllBytes(source.resolveSibling("writer.db-wal"));
        Path wal=db.resolveSibling("reader.db-wal");
        Files.write(db,original);
        Files.write(wal,log);
        var expected=sql.rows(a,writer,QUERY,3);
        var header=ByteBuffer.wrap(log);
        int stride=24+header.getInt(8);
        int current=32;
        while(current+stride<=log.length&&header.getLong(current+8)==header.getLong(16))current+=stride;
        System.out.printf("SQLite fixture: db=%d wal=%d page=%d current=%d tail=%d priorSalt=%b%n",
            original.length,log.length,stride-24,(current-32)/stride,log.length-current,
            current+16<=log.length&&header.getInt(current+8)==header.getInt(16)-1);
        Tests.check(!expected.isEmpty()&&WindowsSqlite.read(db,QUERY,3,()->{}).equals(expected),"matches SQLite writer");
        Tests.check(Arrays.equals(original,Files.readAllBytes(db))&&Arrays.equals(log,Files.readAllBytes(wal))&&
            Files.notExists(db.resolveSibling("reader.db-shm"))&&Files.notExists(db.resolveSibling("reader.db-journal")),
            "native reader never touches fixture sidecars");
        return log;
    }
}
