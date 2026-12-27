import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

final class OneClientTests {
    static void reject(Tests.Action action,String reason)throws Exception{
        try{action.run();}
        catch(IOException e){
            if(e.getMessage()==null||!e.getMessage().contains(reason))throw new AssertionError("Expected "+reason,e);
            Tests.check(true,reason);
            return;
        }
        throw new AssertionError("Expected rejection: "+reason);
    }
    static void run(Path home)throws Exception{
        Path data=Files.createTempDirectory(home,"oneclient-");
        wal(data);
        SqliteFixture.run(data);
        races(data);
        Path root=Files.createDirectories(data.resolve("clusters/example"));
        Path mods=Files.createDirectory(root.resolve("mods"));
        Target target=new Target(root,"test","1.20","fabric","0.16.14","17",mods,root,data,"8","","");
        Path packages=data.resolve("metadata/packages/mods");
        byte[] bytes=Tests.jar("lib","");
        Path local=Files.createDirectories(packages.resolve("local/imported/0123456789abcdef")).resolve("lib.jar");
        Path remote=Files.createDirectories(packages.resolve("modrinth/project/version")).resolve("lib.jar");
        Files.write(local,bytes);
        Files.write(remote,bytes);
        Path link=mods.resolve("lib.jar");
        Files.createSymbolicLink(link,local);
        Path db=data.resolve("user_data.db"),wal=data.resolve("user_data.db-wal");
        Files.delete(wal);
        Files.createSymbolicLink(wal,Files.write(data.resolve("foreign-wal"),log(true,1)));
        reject(()->OneClientSnapshot.query(db,()->{},p->p),"Unsafe OneClient database");
        Files.delete(wal);
        Path manifest=root.resolve(".oneclient-mods.json");
        String entry="{\"path\":\"mods/lib.jar\",\"hash\":\""+UpdateFiles.hash(local,"SHA-1")+"\"}";
        String json="{\"version\":1,\"cluster_id\":8,\"entries\":["+entry+"]}";
        reject(()->new Tests(target).close(),"Missing or redirected OneClient manifest");
        Map<String,String> invalid=Map.of(
            json.replace(":8",":9"),"Wrong OneClient manifest",
            json.replace(entry,""),"Unrecorded OneClient link",
            json.replace(entry,entry+","+entry),"Invalid or ambiguous",
            json.replace("mods/","mods/../mods/"),"Invalid or ambiguous",
            json.replace("lib.jar","Lib.jar"),"Unrecorded OneClient link",
            json.replace("hash","other"),"Invalid or ambiguous",
            json.replace("\"version\":1","\"version\":2,\"version\":1"),"Invalid OneClient manifest",
            json.replace(UpdateFiles.hash(local,"SHA-1"),"0".repeat(40)),"OneClient hash mismatch");
        for(var bad:invalid.entrySet()){
            Files.writeString(manifest,bad.getKey());
            reject(()->new Tests(target).close(),bad.getValue());
        }
        Files.delete(manifest);
        Files.createSymbolicLink(manifest,Files.writeString(data.resolve("other.json"),json));
        reject(()->new Tests(target).close(),"Missing or redirected OneClient manifest");
        Files.delete(manifest);
        Files.writeString(manifest,json);
        reject(()->new Tests(root).close(),"Linked mod outside");
        byte[] blocked=Tests.jar("bbe","");
        Files.write(local,blocked);
        Files.writeString(manifest,json.replace(UpdateFiles.hash(remote,"SHA-1"),UpdateFiles.hash(local,"SHA-1")));
        try(var links=new PinnedDirectory(mods);var packagesDir=new PinnedDirectory(local.getParent());var t=new Tests(target)){
            var beforeLink=links.find("lib.jar");
            var beforePackage=packagesDir.find("lib.jar");
            t.offer("lib",blocked);
            t.offer("allowed",Tests.jar("allowed",""));
            t.offer("ONZm0H7Y",blocked);
            t.offer("consumer",Tests.jar("consumer",",\"depends\":{\"bbe\":\"*\"}"));
            t.prepare();t.install();
            Tests.check(t.reused.isEmpty()&&t.files.keySet().equals(Set.of("allowed"))&&
                t.failed.get("ONZm0H7Y").contains("Download blocked")&&t.failed.get("lib").contains("Better Block Entities")&&
                t.failed.get("consumer").contains("Required dependency blocked"),"blocked managed JAR cannot satisfy a new plan");
            Tests.check(Files.isRegularFile(mods.resolve("allowed.jar"),LinkOption.NOFOLLOW_LINKS)&&
                beforeLink.equals(links.find("lib.jar"))&&beforePackage.equals(packagesDir.find("lib.jar"))&&
                Files.readSymbolicLink(link).equals(local)&&Arrays.equals(blocked,Files.readAllBytes(local))&&
                !Files.exists(mods.resolve("consumer.jar")),"blocked managed link and package unchanged");
        }
        Files.write(local,bytes);
        Files.writeString(manifest,json);
        // Force an actual swap between descriptor acquisition and the post-read identity check.
        try(var t=new Tests(target){
            boolean armed;
            @Override void openedPackage()throws IOException{
                if(armed){
                    armed=false;
                    Files.delete(link);
                    Files.createSymbolicLink(link,remote);
                }
            }
        }){
            t.armed=true;
            reject(t::install,"Entry changed: lib.jar");
        }
        Files.delete(link);
        reject(()->new Tests(target).close(),"Missing manifest-owned");
        Files.createSymbolicLink(link,local);
        Files.writeString(manifest,json.replace(entry,entry+","+entry.replace("lib.jar","missing.jar")));
        reject(()->new Tests(target).close(),"Missing manifest-owned");
        Files.writeString(manifest,json);
        try(var t=new Tests(target)){
            t.installedFixture("lib","r1",bytes);
            t.offer("lib",bytes);
            t.offer("addon",Tests.jar("addon",",\"depends\":{\"lib\":\">=1\"}"));
            t.offer("duplicate",Tests.jar("lib",""));
            t.prepare();
            Tests.check(t.reused.contains("lib")&&t.failed.containsKey("duplicate"),"managed reuse and conflict");
            t.install();
            Tests.check(Files.isRegularFile(mods.resolve("addon.jar"),LinkOption.NOFOLLOW_LINKS),"add alongside link");
        }
        try(var t=new Tests(target)){
            t.offer("lib",Tests.jar("lib",",\"name\":\"replacement\""));
            t.prepare();t.install();
            Tests.check(t.failed.containsKey("lib"),"managed filename reserved");
        }
        try{Installer.publish(link,new byte[]{0});throw new AssertionError("overwrote link");}
        catch(FileAlreadyExistsException expected){Tests.check(expected.getFile().equals("lib.jar"),"exact collision");}
        Tests.check(Files.readSymbolicLink(link).equals(local)&&Arrays.equals(bytes,Files.readAllBytes(local)),
            "managed link and target preserved");
        try(var t=new Tests(target)){
            t.offer("pending",Tests.jar("pending",""));t.prepare();
            Files.delete(link);Files.createSymbolicLink(link,remote);
            reject(t::install,"Target changed");
            Tests.check(Files.notExists(mods.resolve("pending.jar")),"abort before first write");
        }
        try(var t=new Tests(target)){
            t.installedFixture("project","version",bytes);
            t.offer("remoteaddon",Tests.jar("remoteaddon",",\"depends\":{\"lib\":\"*\"}"));t.prepare();t.install();
            Tests.check(Files.isRegularFile(mods.resolve("remoteaddon.jar"))&&Files.readSymbolicLink(link).equals(remote)&&
                Arrays.equals(bytes,Files.readAllBytes(remote)),"remote provider without explicit reuse");
        }
        try(var t=new Tests(target)){
            Files.writeString(manifest,json.replace(":8",":7"));
            reject(t::install,"Wrong OneClient manifest");
        }
        Files.writeString(manifest,json);
        try(var t=new Tests(target)){
            Files.writeString(manifest,json+" ");
            reject(t::install,"Target changed");
        }
        Files.writeString(manifest,json);
        try(var t=new Tests(target)){
            byte[] damaged=bytes.clone();damaged[0]^=1;
            var time=Files.getLastModifiedTime(remote);
            Files.write(remote,damaged);Files.setLastModifiedTime(remote,time);
            reject(t::install,"OneClient hash mismatch");
        }
        Files.delete(remote);
        reject(()->new Tests(target).close(),"Missing, oversized or nonregular");
        Files.createSymbolicLink(remote,local);
        reject(()->new Tests(target).close(),"Missing, oversized or nonregular");
        Files.delete(remote);Files.delete(remote.getParent());
        Files.createSymbolicLink(remote.getParent(),local.getParent());
        reject(()->new Tests(target).close(),"Cannot securely open");
        Files.delete(link);
        Path outside=Files.write(data.resolve("lib.jar"),bytes);
        for(Path path:List.of(outside,mods.relativize(local),local.getParent().resolve("../0123456789abcdef/lib.jar"))){
            Files.createSymbolicLink(link,path);
            reject(()->new Tests(target).close(),"Untrusted OneClient link");
            Files.delete(link);
        }
        Files.createSymbolicLink(mods.resolve("extra.txt"),local);
        reject(()->new Tests(target).close(),"Unrecorded OneClient link");
    }


    private static void races(Path home)throws Exception{
        Path root=Files.createDirectory(home.resolve("swap"));
        Path mods=Files.createDirectory(root.resolve("mods"));
        Path parked=root.resolve("parked");
        boolean[] redirected={false};
        Path foreign=Files.createDirectory(home.resolve("foreign"));
        Path sentinel=Files.writeString(foreign.resolve("keep"),"untouched");
        try(var t=new Tests(root){
            @Override void beforePublication(String name)throws IOException{
                redirected[0]=true;
                Files.move(mods,parked);
                Files.createSymbolicLink(mods,foreign);
            }
        }){
            t.offer("first",Tests.jar("first",""));
            t.offer("later",Tests.jar("later",""));
            t.prepare();
            Tests.check(t.files.size()==2&&t.inspected.size()==2,"swap test requires staged writes "+t.failed);
            reject(t::install,"Cannot securely open");
        }
        // Discard ran while the old name was redirected. No path-based staging cleanup is allowed.
        Tests.check(redirected[0]&&Files.notExists(parked.resolve("later.jar"))&&Files.isSymbolicLink(mods)&&Files.readString(sentinel).equals("untouched")&&
            Files.notExists(foreign.resolve("first.jar"))&&Files.notExists(parked.resolve("first.jar"))&&
            Files.notExists(foreign.resolve("later.jar")),"redirect rejected and cleanup did not traverse");
        Files.delete(mods);Files.move(parked,mods);
        byte[] original=Tests.jar("base","");
        Path file=Files.write(mods.resolve("base.jar"),original);
        try(var dir=new PinnedDirectory(mods)){
            var before=dir.find("base.jar");
            reject(()->dir.read("base.jar",before,100000,()->{
                Files.move(file,root.resolve("old.jar"));
                Files.createSymbolicLink(file,sentinel);
            }),"changed: base.jar");
            Files.delete(file);Files.move(root.resolve("old.jar"),file);
            try(var scratch=new PinnedDirectory.Scratch(original)){
                Path collision=mods.resolve("collision.jar");
                reject(()->dir.publish("collision.jar",scratch,()->Files.createSymbolicLink(collision,sentinel)),
                    "Exclusive descriptor clone failed");
                Tests.check(Files.isSymbolicLink(collision)&&Files.readString(sentinel).equals("untouched"),"late collision preserved");
                Files.delete(collision);
            }
        }
        try(var t=new Tests(root){
            boolean blocked;
            @Override void checkLauncher()throws IOException{
                if(blocked)throw new IOException("fixture launcher restarted");
            }
            @Override void beforePublication(String name){blocked=true;}
        }){
            t.offer("cancelled",Tests.jar("cancelled",""));t.prepare();
            reject(t::install,"fixture launcher restarted");
            Tests.check(Files.notExists(mods.resolve("cancelled.jar")),"launcher guard aborts before publication");
        }
        try(var t=new Tests(root)){
            var time=Files.getLastModifiedTime(file);
            byte[] change=original.clone();change[0]^=1;
            Files.write(file,change);Files.setLastModifiedTime(file,time);
            reject(t::install,"Target changed");
            Files.write(file,original);
        }
        try(var t=new Tests(root){
            int count;
            @Override void beforePublication(String name)throws IOException{
                if(++count==2)Files.write(file,new byte[]{1});
            }
        }){
            // Force separate dependency levels to exercise drift between groups.
            t.offer("alpha",Tests.jar("alpha",""));
            t.offer("beta",Tests.jar("beta",""),new Resolver.Need("alpha",""));
            t.offer("gamma",Tests.jar("gamma",""),new Resolver.Need("beta",""));
            t.prepare();
            reject(t::install,"Target changed");
            Tests.check(t.count==2&&Files.isRegularFile(mods.resolve("alpha.jar"))&&
                Files.notExists(mods.resolve("beta.jar"))&&Files.notExists(mods.resolve("gamma.jar")),"batch halted on drift");
        }
        // No named staging directory survives to be swapped. Closing an anonymous handle
        // twice must leave replacement names and unrelated contents alone.
        var scratch=new PinnedDirectory.Scratch(original);
        Path alias=Files.createSymbolicLink(root.resolve("stage"),foreign);
        scratch.close();scratch.close();
        reject(scratch::check,"Staging changed");
        Tests.check(Files.isSymbolicLink(alias)&&Files.readString(sentinel).equals("untouched"),"descriptor-only cleanup");
    }

    // Minimal SQLite database: empty schema leaf, one 512-byte page, WAL format.
    private static byte[] page(int version){
        var b=ByteBuffer.allocate(512);
        b.put("SQLite format 3\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        b.putShort((short)512).putShort((short)0x0202).putInt(0x00402020);
        b.putInt(24,1).putInt(28,1).putInt(44,4).putInt(56,1).putInt(60,version);
        b.putInt(92,1).putInt(96,3045000).put(100,(byte)13).putShort(105,(short)512);
        return b.array();
    }

    private static byte[] log(boolean little,int... commits){
        var w=ByteBuffer.allocate(32+536*commits.length);
        w.putInt(little?0x377f0682:0x377f0683).putInt(3007000).putInt(512).putInt(0).putLong(123456789L);
        long first=0,second=0;
        for(int i=-1;i<commits.length;i++){
            int offset=i<0?0:32+i*536;
            if(i>=0){
                w.position(offset);
                w.putInt(1).putInt(commits[i]).putLong(123456789L).putLong(0).put(page(i+2));
            }
            ByteBuffer input=ByteBuffer.allocate(i<0?24:520);
            input.put(w.array(),offset,i<0?24:8);
            if(i>=0)input.put(w.array(),offset+24,512);
            input.flip().order(little?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
            while(input.hasRemaining()){
                first=(first+second+Integer.toUnsignedLong(input.getInt()))&0xffffffffL;
                second=(second+first+Integer.toUnsignedLong(input.getInt()))&0xffffffffL;
            }
            int checksum=offset+(i<0?24:16);
            w.putInt(checksum,(int)first).putInt(checksum+4,(int)second);
        }
        return w.array();
    }

    private static void wal(Path data)throws Exception{
        byte[] base=page(1);
        Path db=Files.write(data.resolve("user_data.db"),base);
        Path wal=data.resolve("user_data.db-wal"),journal=data.resolve("user_data.db-journal");
        Path shm=data.resolve("user_data.db-shm");
        Tests.check(OneClientSnapshot.launcher("/Applications/OneClient.app/Contents/MacOS/OneClient")&&
            OneClientSnapshot.launcher("C:\\OneClient.exe")&&!OneClientSnapshot.launcher("/bin/java"),"launcher filter");
        // Force more changes than the previous three-attempt window.
        int[] attempts={0};
        boolean fresh=WindowsSqlite.stableRead(db,image->{
            if(++attempts[0]<=4)Files.write(db,page(1+attempts[0]));
            return Arrays.equals(image,page(5));
        });
        Tests.check(fresh&&attempts[0]==5,"retried read returned only the last stable image");
        Files.write(db,base);
        for(int n=0;n<2;n++){
            if(n==1)Files.createFile(wal);
            reject(()->OneClientSnapshot.query(db,()->{throw new IOException("busy");},p->p),"busy");
            Tests.check(OneClientSnapshot.query(db,()->{},p->Arrays.equals(p,base)),"private clean image");
            reject(()->OneClientSnapshot.query(db,()->{},p->Files.write(db,page(9))),"changed during discovery");
            Files.write(db,base);
            Tests.check(WindowsSqlite.read(db,"PRAGMA user_version",1,()->{}).equals(List.of(List.of("1"))),"clean SQLite");
        }
        for(boolean little:List.of(true,false)){
            byte[] log=log(little,1,1,0);
            Files.write(wal,log);
            byte[] wiped=OneClientSnapshot.query(db,()->{},p->{
                Tests.check(Arrays.equals(p,page(3)),"last committed page");
                return p;
            });
            Tests.check(Arrays.equals(wiped,new byte[wiped.length]),"private image cleared");
            Tests.check(WindowsSqlite.read(db,"PRAGMA user_version",1,()->{}).equals(List.of(List.of("3"))),
                    "native SQLite sees committed version only");
            Tests.check(Arrays.equals(base,Files.readAllBytes(db))&&Arrays.equals(log,Files.readAllBytes(wal))&&
                Files.notExists(shm)&&Files.notExists(journal),"source and sidecars untouched");
        }
        byte[][] scratch=new byte[1][];
        reject(()->OneClientSnapshot.query(db,()->{},p->{
            scratch[0]=p;throw new IOException("query failed");
        }),"query failed");
        Tests.check(Arrays.equals(scratch[0],new byte[512]),"cleanup after query failure");
        int[] checks={0};
        reject(()->OneClientSnapshot.query(db,()->{
            if(++checks[0]==3)throw new IOException("launcher restarted");
        },p->p),"launcher restarted");
        Files.write(journal,new byte[]{1});
        reject(()->OneClientSnapshot.query(db,()->{},p->p),"rollback journal");
        Files.delete(journal);
        byte[] valid=log(true,1);
        for(int index:new int[]{0,8,24,32,40,48,100}){
            byte[] bad=valid.clone();bad[index]^=1;
            Files.write(wal,bad);
            reject(()->OneClientSnapshot.query(db,()->{},p->p),"Invalid or incomplete OneClient WAL");
        }
        for(byte[] bad:List.of(log(true,0),Arrays.copyOf(valid,valid.length-1),
            Arrays.copyOf(log(true,1,1),valid.length+535),new byte[10])){
            Files.write(wal,bad);
            reject(()->OneClientSnapshot.query(db,()->{},p->p),"Invalid or incomplete OneClient WAL");
        }
        byte[] mixed=log(true,1,1,1);
        ByteBuffer.wrap(mixed).putLong(32+536+8,-1L);
        Files.write(wal,mixed);
        reject(()->OneClientSnapshot.query(db,()->{},p->p),"Invalid or incomplete OneClient WAL");
        Files.write(wal,valid);
        var time=Files.getLastModifiedTime(wal);
        reject(()->OneClientSnapshot.query(db,()->{},p->{
            Files.write(wal,log(false,1));Files.setLastModifiedTime(wal,time);return p;
        }),"changed during discovery");
        reject(()->OneClientSnapshot.query(db,()->{},p->Files.write(db,page(4))),"changed during discovery");
        reject(()->OneClientSnapshot.query(db,()->{},p->Files.createFile(shm)),"changed during discovery");
        Files.delete(shm);
        reject(()->OneClientSnapshot.query(db,()->{},p->Files.createFile(journal)),"changed during discovery");
        Files.delete(journal);
    }
}
