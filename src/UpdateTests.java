import java.io.IOException;
import java.nio.file.*;
import java.util.*;

class UpdateTests {
    static class Feed extends ModUpdates {
        final Map<String,Json> published=new HashMap<>();
        final Map<String,byte[]> payload=new HashMap<>();
        final List<String> log;
        int downloads;

        Feed(Target target,List<String> log)throws IOException{
            super(target,"17",log::add);
            this.log=log;
        }

        @Override void verifyGame(){}
        @Override Map<String,Json> lookup(List<String> hashes){
            Map<String,Json> matched=new HashMap<>(published);
            matched.keySet().retainAll(hashes);
            return matched;
        }
        @Override byte[] fetchArtifact(String url)throws IOException{
            downloads++;
            byte[] data=payload.get(url);
            if(data==null)throw new IOException("Missing synthetic download");
            return data;
        }
        @Override String read(String url)throws IOException{
            if(!cache.containsKey(url))throw new IOException("Missing synthetic response "+url);
            return cache.get(url);
        }

        void project(String project,byte[] old,String... versions)throws Exception{
            String current=release(project,"old","2025-01-01","1.20","fabric",old,"[]");
            published.put(hash(old),Json.parse(current));
            List<String> releases=new ArrayList<>(List.of(current));
            releases.addAll(List.of(versions));
            cache.put(MR+"project/"+project+"/version","["+String.join(",",releases)+"]");
        }
        String release(String project,String id,String date,String game,String loader,byte[] data,String dependencies)throws Exception{
            String url="https://cdn.modrinth.com/data/"+project+"/versions/"+id+"/"+id+".jar";
            payload.put(url,data);
            return """
                {"project_id":"%s","id":"%s","date_published":"%sT00:00:00Z","version_type":"release",
                "game_versions":["%s"],"loaders":["%s"],"dependencies":%s,
                "files":[{"primary":true,"filename":"%s.jar","url":"%s","hashes":{"sha512":"%s"}}]}
                """.formatted(project,id,date,game,loader,dependencies,id,url,hash(data));
        }
        void latest(String project,byte[] old,byte[] next)throws Exception{
            project(project,old,release(project,"new","2025-02-01","1.20","fabric",next,"[]"));
        }
    }

    static String hash(byte[] bytes)throws Exception{return Installer.digest(bytes,128);}
    static byte[] mod(String id,String version)throws IOException{return Tests.versionedJar(id,version,"");}
    static Path localJar(Path mods,String filename,byte[] data)throws IOException{return Files.write(mods.resolve(filename),data);}
    static boolean status(Feed feed,String file,String reason){
        return feed.log.stream().anyMatch(line->line.contains(file)&&line.contains(reason));
    }
    static Target target(Path root)throws IOException{
        Path mods=Files.createDirectories(root.resolve("mods")).toRealPath();
        return new Target(mods.getParent(),"Fixture","1.20","fabric","0.16.14","17",mods,
            mods.getParent(),root.toAbsolutePath(),"1","","");
    }
    static List<UpdateFiles.Replacement> replacements(Feed feed){
        return feed.changes.stream().map(ModUpdates.Change::file).toList();
    }
    static void run(Path base)throws Exception{
        Target excludedTarget=target(base.resolve("excluded-update"));
        byte[] excludedOld=mod("local_fixture","1.0"), ordinaryOld=mod("ordinary_fixture","1.0");
        Path excludedJar=localJar(excludedTarget.mods(),"renamed.jar",excludedOld);
        Path ordinaryJar=localJar(excludedTarget.mods(),"ordinary.jar",ordinaryOld);
        try(var feed=new Feed(excludedTarget,new ArrayList<>())){
            feed.latest("g96Z4WVZ",excludedOld,mod("local_fixture","2.0"));
            feed.project("ORDINARY",ordinaryOld,feed.release("ORDINARY","new","2025-02-01",
                "1.20","fabric",mod("ordinary_fixture","2.0"),
                "[{\"dependency_type\":\"required\",\"project_id\":\"g96Z4WVZ\"}]"));
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.changes.isEmpty()&&feed.downloads==0&&status(feed,"renamed.jar","BadOptimizations")&&
                status(feed,"ordinary.jar","BadOptimizations"),"excluded update and dependent update stop before download");
            Tests.check(Arrays.equals(Files.readAllBytes(excludedJar),excludedOld)&&
                Arrays.equals(Files.readAllBytes(ordinaryJar),ordinaryOld),"update exclusion preserves both originals");
        }
        var linked=new UpdateOwnership("linked",true,Map.of(
            "ordinary.jar",new UpdateOwnership.Link("","", "",true,false),
            "wanted.jar",new UpdateOwnership.Link("","","PROJECT1",true,false),
            "linked.jar",new UpdateOwnership.Link("","modpack","PROJECT2",true,false)),
            Map.of(),Map.of(),List.of(new UpdateOwnership.PackWant("modpack:modrinth:fixture","","PROJECT1")));
        Tests.check(linked.managedBy("wanted.jar").contains("Required by added modpack"),"specific added-pack ownership beats a generic linked-pack flag");
        Tests.check(linked.managedBy("ordinary.jar").contains("ownership unconfirmed")&&linked.managedBy("linked.jar").equals("Linked modpack"),
            "linked pack distinguishes explicit and ambiguous records");
        var target=target(base.resolve("update-fixture"));
        Path applyMods=target.mods();
        Path mods=applyMods;
        byte[] old=mod("outside_catalog","1.0.0"),next=mod("outside_catalog","1.1.0");
        byte[] other=mod("second","1.0.0"),otherNext=mod("second","2.0.0");
        Path original=localJar(mods,"renamed.jar",old);
        Path second=localJar(mods,"second.jar",other);
        Path linkedMod=localJar(mods,"linked.jar",mod("linked_fixture","1.0"));
        Path cacheLink=Files.createLink(base.resolve("cache-original.jar"),linkedMod);
        Path disabled=localJar(mods,"sleeping.jar.disabled",mod("sleeping","1.0"));
        var statuses=new ArrayList<String>();
        try(var feed=new Feed(target,statuses)){
            feed.latest("OUTSIDE1",old,next);
            feed.latest("SECOND01",other,otherNext);
            feed.latest("LINKED01",Files.readAllBytes(cacheLink),mod("linked_fixture","2.0"));
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.changes.size()==2&&status(feed,"renamed.jar","1.0.0 → 1.1.0"),"outside-catalog update and version preview");
            Tests.check(Files.isSameFile(linkedMod,cacheLink)&&status(feed,"linked.jar","READ ONLY")&&Arrays.equals(Files.readAllBytes(original),old),"preview leaves original and original hard link intact");
            Tests.check(status(feed,"sleeping.jar.disabled","DISABLED")&&feed.downloads==2,"disabled not downloaded");
            List<UpdateFiles.Replacement> replacements=replacements(feed);
            Path stage=replacements.getFirst().staged();
            byte[] verified=Files.readAllBytes(stage);
            Files.write(stage,new byte[]{9});
            Tests.blocked(()->UpdateFiles.apply(applyMods,replacements,()->{},statuses::add,UpdateFiles::atomicSwap),"altered staging blocks writes");
            Files.write(stage,verified);
            Files.write(original,new byte[]{2});
            Tests.blocked(()->UpdateFiles.apply(applyMods,replacements,()->{},statuses::add,UpdateFiles::atomicSwap),"stale original blocks writes");
            Files.write(original,old);
            int[] moves={0};
            Tests.blocked(()->UpdateFiles.apply(applyMods,replacements,()->{},statuses::add,(from,to)->{
                if(++moves[0]==2)throw new IOException("Injected second-file failure");
                UpdateFiles.atomicSwap(from,to);
            }),"failure rolls back batch");
            Tests.check(moves[0]==2&&Arrays.equals(Files.readAllBytes(original),old)&&Arrays.equals(Files.readAllBytes(second),other),
                "rollback restores exact original bytes");
            Path backup=UpdateFiles.apply(applyMods,replacements,()->{},statuses::add,UpdateFiles::atomicSwap);
            Tests.check(Arrays.equals(Files.readAllBytes(original),next)&&Arrays.equals(Files.readAllBytes(second),otherNext),
                "apply replaces exact paths");
            Tests.check(Files.isSameFile(linkedMod,cacheLink)&&Arrays.equals(Files.readAllBytes(backup.resolve("originals/renamed.jar")),old),
                "OneClient hard-linked cache and independent backup are unchanged");
            Tests.check(Files.isRegularFile(backup.resolve("recovery.txt"))&&Files.exists(disabled)&&
                !Files.exists(mods.resolve("new.jar"))&&!Files.exists(mods.getParent().resolve(".modorbit-update.lock")),
                "no duplicate JAR, recovery manifest and released lock");
        }

        target=target(base.resolve("skip-fixture"));
        mods=target.mods();
        byte[] dup=mod("duplicate","1.0"),managed=mod("managed","1.0"),current=mod("current","1.0");
        byte[] incompatible=mod("incompatible","1.0"),wrongLoader=mod("side","1.0"),excluded=mod("retired","1.0");
        byte[] badHash=mod("badhash","1.0"),unknown=mod("unknown","1.0"),sameVersion=mod("same","1.0");
        byte[] pin=mod("library","1.0"),consumer=Tests.versionedJar("consumer","1.0",",\"depends\":{\"library\":\"<2\"}");
        byte[] hashTwin=mod("hashtwin","1.0");
        localJar(mods,"dup-A.jar",dup);
        localJar(mods,"dup-B.jar",dup);
        localJar(mods,"managed.jar",managed);
        localJar(mods,"current.jar",current);
        localJar(mods,"incompatible.jar",incompatible);
        localJar(mods,"loader.jar",wrongLoader);
        localJar(mods,"excluded.jar",excluded);
        localJar(mods,"bad-hash.jar",badHash);
        localJar(mods,"unknown.jar",unknown);
        localJar(mods,"same-version.jar",sameVersion);
        localJar(mods,"pin.jar",pin);
        localJar(mods,"consumer.jar",consumer);
        localJar(mods,"hash-twin.jar",hashTwin);
        try(var feed=new Feed(target,new ArrayList<>())){
            feed.latest("DUPLICATE",dup,mod("duplicate","2.0"));
            feed.latest("MANAGED1",managed,mod("managed","2.0"));
            feed.project("CURRENT1",current);
            feed.latest("INCOMPAT",incompatible,Tests.versionedJar("incompatible","2.0",",\"depends\":{\"fabricloader\":\">=99\"}"));
            feed.project("BADSIDES",wrongLoader,
                feed.release("BADSIDES","new","2025-02-01","1.20","forge",mod("side","2.0"),"[]"),
                feed.release("BADSIDES","other","2025-03-01","1.20.1","fabric",mod("side","2.1"),"[]"));
            feed.latest("q4fx1eTg",excluded,mod("retired","2.0"));
            feed.latest("BADHASH1",badHash,mod("badhash","2.0"));
            feed.payload.put("https://cdn.modrinth.com/data/BADHASH1/versions/new/new.jar",new byte[]{42});
            feed.latest("SAMEVER1",sameVersion,Tests.versionedJar("same","1.0",",\"name\":\"Different build\""));
            feed.latest("LIBRARY1",pin,mod("library","2.0"));
            feed.project("TWINHASH",hashTwin,feed.release("TWINHASH","second-old","2025-01-02","1.20","fabric",hashTwin,"[]"));
            var owner=new UpdateOwnership("",true,Map.of("managed.jar",new UpdateOwnership.Link("","fixture-bundle","",true,false)),Map.of(),Map.of(),List.of());
            feed.prepare(owner);
            Tests.check(feed.changes.isEmpty(),"all negative fixture files preserved "+feed.log);
            Tests.check(status(feed,"dup-A.jar","Ambiguous")&&status(feed,"dup-B.jar","Ambiguous"),"duplicates skipped");
            Tests.check(status(feed,"managed.jar","OneClient bundle"),"bundle pin respected");
            Tests.check(status(feed,"current.jar","CURRENT"),"already current status");
            Tests.check(status(feed,"incompatible.jar","rejects")&&status(feed,"loader.jar","No newer stable"),"loader, game and runtime filters");
            Tests.check(status(feed,"excluded.jar","Excluded"),"retired catalog exclusion survives update scans");
            Tests.check(status(feed,"bad-hash.jar","SHA-512 mismatch"),"unverified downloaded content rejected");
            Tests.check(status(feed,"unknown.jar","Unknown source")&&status(feed,"hash-twin.jar","exactly one"),"unknown and ambiguous provenance");
            Tests.check(status(feed,"same-version.jar","strictly newer"),"date alone cannot update");
            Tests.check(status(feed,"pin.jar","consumer.jar requires"),"reverse Fabric dependency protects existing mod");
        }

        target=target(base.resolve("dependencies-fixture"));
        mods=target.mods();
        byte[] plugin=mod("plugin","1.0"),lib=mod("lib","1.0"),missing=mod("missing","1.0");
        localJar(mods,"plugin.jar",plugin);
        localJar(mods,"lib.jar",lib);
        localJar(mods,"missing.jar",missing);
        try(var feed=new Feed(target,new ArrayList<>())){
            feed.latest("LIBRARY2",lib,mod("lib","2.0"));
            feed.project("PLUGIN01",plugin,feed.release("PLUGIN01","new","2025-02-01","1.20","fabric",
                Tests.versionedJar("plugin","2.0",",\"depends\":{\"lib\":\">=2\"}"),
                "[{\"dependency_type\":\"required\",\"project_id\":\"LIBRARY2\",\"version_id\":\"new\"}]"));
            feed.project("MISSING1",missing,feed.release("MISSING1","new","2025-02-01","1.20","fabric",mod("missing","2.0"),
                "[{\"dependency_type\":\"required\",\"project_id\":\"NOTHERE1\"}]"));
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.changes.size()==2&&status(feed,"missing.jar","Requires installed Modrinth project"),"coordinated exact dependency; no new projects installed");
        }
        localJar(mods,"broken.jar",new byte[]{1,2,3});
        try(var feed=new Feed(target,new ArrayList<>())){
            feed.latest("LIBRARY2",lib,mod("lib","2.0"));
            Tests.blocked(()->feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of())),
                "uninspectable active JAR aborts the inventory");
            Tests.check(feed.changes.isEmpty()&&feed.downloads==0,"uninspectable active JAR blocks unsafe updates");
        }
    }

    // Optional end-to-end run against a disposable OneClient SQLite fixture.
    public static void main(String[] args)throws Exception{
        Target target=Target.open(Path.of(args[0]));
        if(!Files.isRegularFile(target.root().resolve(".modorbit-test-fixture")))
            throw new IOException("Run this test only with the disposable OneClient fixture.");
        Path jar=target.mods().resolve("fixture.jar");
        byte[] original=mod("fixture","1.0"),replacement=mod("fixture","2.0");
        Files.write(jar,original,StandardOpenOption.CREATE_NEW);
        byte[] managed=mod("managed","1.0");
        Path managedJar=localJar(target.mods(),"bundle.jar",managed);
        byte[] override=mod("override","1.0"), wanted=mod("wanted","1.0");
        Path overrideJar=localJar(target.mods(),"override.jar",override);
        Path wantedJar=localJar(target.mods(),"wanted.jar",wanted);
        var ownership=UpdateOwnership.read(target);
        String review=ownership.review(target);
        Tests.check(review.contains("bundle.jar   /   OneClient bundle")&&review.contains("override.jar   /   OneClient override lock")&&
            review.contains("wanted.jar   /   Required by added modpack"),"read-only managed review names owners");
        try(var feed=new Feed(target,new ArrayList<>())){
            Path staged=Files.write(feed.stage.resolve("injected.jar"),replacement);
            var file=new UpdateFiles.Replacement(jar.getFileName().toString(),hash(original),staged,hash(replacement));
            feed.changes.add(new ModUpdates.Change(file,"1.0","2.0","injected.jar",
                Installer.inspect(staged,feed.loader,feed.game),Json.parse("{\"project_id\":\"g96Z4WVZ\"}")));
            try{feed.apply();throw new AssertionError("Excluded update was applied");}
            catch(IOException ex){Tests.check(ex.getMessage().contains("BadOptimizations"),"apply checks excluded project identity");}
            feed.changes.clear();
            feed.latest("FIXTURE1",original,replacement);
            feed.latest("MANAGED2",managed,mod("managed","2.0"));
            feed.latest("OVERRIDE",override,mod("override","2.0"));
            feed.latest("WANTED01",wanted,mod("wanted","2.0"));
            feed.preview();
            Tests.check(feed.changes.size()==1&&Arrays.equals(Files.readAllBytes(jar),original),"registered OneClient preview is read-only");
            Tests.check(status(feed,"bundle.jar","OneClient bundle")&&status(feed,"override.jar","override lock")&&
                status(feed,"wanted.jar","Required by added modpack")&&feed.downloads==1,
                "managed ownership blocks candidate downloads");
            Path manifest=target.root().resolve(".oneclient-mods.json");
            Files.writeString(manifest,"{}",StandardOpenOption.CREATE_NEW);
            Tests.blocked(feed::apply,"OneClient ownership change invalidates approval");
            Tests.check(Arrays.equals(Files.readAllBytes(jar),original),"ownership rejection leaves original untouched");
            Files.delete(manifest);
            Path backup=feed.apply();
            Tests.check(Arrays.equals(Files.readAllBytes(jar),replacement)&&Arrays.equals(Files.readAllBytes(managedJar),managed)&&
                Arrays.equals(Files.readAllBytes(overrideJar),override)&&Arrays.equals(Files.readAllBytes(wantedJar),wanted)&&
                Arrays.equals(Files.readAllBytes(backup.resolve("originals/fixture.jar")),original),
                "registered OneClient apply and recovery");
        }
        System.out.println("PASS isolated OneClient preview and apply");
    }

}
