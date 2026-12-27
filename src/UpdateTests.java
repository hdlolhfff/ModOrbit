import java.io.IOException;
import java.nio.file.*;
import java.util.*;

class UpdateTests {
    static class Feed extends ModUpdates {
        final Map<String,Json> published=new HashMap<>();
        final Map<String,byte[]> payload=new HashMap<>();
        final List<String> log;
        int downloads;
        final List<String> requested=new ArrayList<>();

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
        @Override byte[] download(String url)throws IOException{
            requested.add(url);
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
            String url=Tests.artifact(project,id);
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
    // Exercise the legacy rollback helper only on synthetic fixtures, outside application staging.
    static List<UpdateFiles.Replacement> replacements(Feed feed)throws Exception{
        List<UpdateFiles.Replacement> result=new ArrayList<>();
        Path folder=Files.createTempDirectory(feed.mods.getParent(),"synthetic-");
        for(var change:feed.changes){
            var f=change.file();
            byte[] bytes=null;
            for(byte[] b:feed.payload.values())if(hash(b).equals(f.replacement()))bytes=b;
            if(bytes==null)throw new AssertionError("Missing synthetic replacement");
            Path staged=Files.write(folder.resolve(f.name()),bytes,StandardOpenOption.CREATE_NEW);
            result.add(new UpdateFiles.Replacement(f.name(),f.original(),staged,f.replacement()));
        }
        return result;
    }
    static void blockedUpdates(Path base)throws Exception{
        var target=target(base.resolve("blocked-updates"));
        var originals=new LinkedHashMap<String,byte[]>();
        try(var feed=new Feed(target,new ArrayList<>())){
            feed.cache.put(Resolver.MR+"project/mouse-tweaks","{\"id\":\"aC3cM3Vq\",\"slug\":\"mouse-tweaks\"}");
            feed.cache.put(Resolver.MR+"project/better-block-entities","{\"id\":\"ONZm0H7Y\",\"slug\":\"better-block-entities\"}");
            for(String project:List.of("aC3cM3Vq","ONZm0H7Y","mouse-tweaks","better-block-entities","OTHER01","OTHER02")){
                String id=switch(project){
                    case "OTHER01" -> "bbe";
                    case "OTHER02" -> "mousetweaks";
                    default -> "renamed"+originals.size();
                };
                byte[] old=mod(id,"1.0");
                originals.put(project+".jar",old);
                feed.latest(project,old,mod(id,"2.0"));
            }
            originals.put("owned.jar",mod("owned","1.0"));
            feed.latest("OTHER03",originals.get("owned.jar"),mod("owned","2.0"));
            originals.put("consumer.jar",mod("consumer","1.0"));
            feed.project("CONSUMER",originals.get("consumer.jar"),
                feed.release("CONSUMER","new","2025-02-01","1.20","fabric",mod("consumer","2.0"),
                    "[{\"dependency_type\":\"required\",\"project_id\":\"ONZm0H7Y\"}]"));
            for(var entry:originals.entrySet())localJar(target.mods(),entry.getKey(),entry.getValue());
            var link=new UpdateOwnership.Link(ManagedJars.hash(originals.get("owned.jar"),"SHA-1"),"","aC3cM3Vq",true,false);
            feed.prepare(new UpdateOwnership("",false,Map.of("owned.jar",link),Map.of(),Map.of(),List.of()));
            Tests.check(feed.downloads==0&&feed.changes.isEmpty(),"no blocked update payload requests "+feed.log);
            for(var entry:originals.entrySet()){
                String name=entry.getKey();
                Tests.check(status(feed,name,name.equals("consumer.jar")?"Required dependency blocked":"Download blocked")&&
                    Arrays.equals(entry.getValue(),Files.readAllBytes(target.mods().resolve(name))),"update skip and preserve "+name+" "+feed.log);
            }
        }
        var similar=target(base.resolve("unrelated-update"));
        try(var feed=new Feed(similar,new ArrayList<>())){
            byte[] old=mod("bbe_plus","1.0");
            localJar(similar.mods(),"MouseTweaks-extra.jar",old);
            feed.project("AtOSAunf",old,feed.release("AtOSAunf","new","2025-02-01","1.20","fabric",
                mod("bbe_plus","2.0"),"[{\"dependency_type\":\"optional\",\"project_id\":\"ONZm0H7Y\"}]"));
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.downloads==1&&feed.changes.size()==1,"similar names and optional references remain eligible "+feed.log);
        }
    }
    static void policyGraph(Path base)throws Exception{
        var target=target(base.resolve("update-policy-graph"));
        var empty=new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of());
        try(var feed=new Feed(target,new ArrayList<>())){
            byte[] mouse=mod("mousetweaks","1.0");
            localJar(target.mods(),"preserved.jar",mouse);
            feed.project(Resolver.MOUSE,mouse);
            byte[] library=mod("bridge","1.0");
            localJar(target.mods(),"bridge.jar",library);
            feed.project("BRIDGE01",library);
            feed.published.put(hash(library),Json.parse(feed.release("BRIDGE01","old","2025-01-01","1.20","fabric",library,
                "[{\"dependency_type\":\"required\",\"project_id\":\"aC3cM3Vq\"}]")));
            byte[] middle=Tests.versionedJar("middle","1.0",",\"depends\":{\"bridge\":\"*\"}");
            localJar(target.mods(),"middle.jar",middle);
            feed.project("MIDDLE01",middle);
            feed.cache.put(Resolver.MR+"version/embed","{\"id\":\"embed\",\"project_id\":\"ONZm0H7Y\"}");
            for(String id:List.of("upstream","fabric","conflict","fallback","reverse")){
                byte[] old=mod(id,"1.0");
                localJar(target.mods(),id+".jar",old);
                String deps=switch(id){
                    case "upstream" -> "[{\"dependency_type\":\"required\",\"project_id\":\"MIDDLE01\"}]";
                    case "conflict" -> "[{\"dependency_type\":\"incompatible\",\"project_id\":\"aC3cM3Vq\"}]";
                    case "fallback" -> "[{\"dependency_type\":\"embedded\",\"version_id\":\"embed\"}]";
                    default -> "[]";
                };
                byte[] next=Tests.versionedJar(id,"3.0",id.equals("fabric")?",\"depends\":{\"middle\":\"*\"}":"");
                String latest=feed.release(id,"latest","2025-04-01","1.20","fabric",next,deps);
                if(id.equals("fallback"))feed.project(id,old,latest,
                    feed.release(id,"direct","2025-03-01","1.20","fabric",mod(id,"2.5"),
                        "[{\"dependency_type\":\"embedded\",\"project_id\":\"aC3cM3Vq\"}]"),
                    feed.release(id,"safe","2025-02-01","1.20","fabric",mod(id,"2.0"),"[]"));
                else feed.project(id,old,latest);
            }
            // The preserved blocked JAR pins a different project. Dropping
            // its hash lookup would silently lose this reverse constraint.
            feed.published.put(hash(mouse),Json.parse(feed.release(Resolver.MOUSE,"old","2025-01-01","1.20","fabric",mouse,
                "[{\"dependency_type\":\"required\",\"project_id\":\"reverse\",\"version_id\":\"old\"}]")));
            feed.prepare(empty);
            Tests.check(feed.changes.size()==1&&feed.changes.getFirst().file().name().equals("fallback.jar")&&
                status(feed,"fallback.jar","Embedded dependency blocked"),"safe older update only "+feed.log);
            Tests.check(feed.downloads==3&&feed.requested.containsAll(List.of(Tests.artifact("fallback","safe"),
                Tests.artifact("fabric","latest"),Tests.artifact("reverse","latest"))),
                "no transfer of embedded releases, upstream dependent or conflicting update "+feed.requested);
            Tests.check(status(feed,"upstream.jar","blocked through middle.jar")&&status(feed,"fabric.jar","unsafe provider")&&
                status(feed,"conflict.jar","Incompatible with preserved")&&status(feed,"reverse.jar","preserved.jar")&&
                Arrays.equals(mouse,Files.readAllBytes(target.mods().resolve("preserved.jar"))),"mixed graph and reverse pin "+feed.log);
        }
        var unknown=target(base.resolve("unknown-blocked-source"));
        try(var feed=new Feed(unknown,new ArrayList<>())){
            localJar(unknown.mods(),"unidentified.jar",mod("bbe","1.0"));
            byte[] old=mod("compatible","1.0");
            localJar(unknown.mods(),"compatible.jar",old);
            feed.project("COMPAT01",old,feed.release("COMPAT01","new","2025-02-01","1.20","fabric",mod("compatible","2.0"),
                "[{\"dependency_type\":\"incompatible\",\"project_id\":\"ONZm0H7Y\",\"version_id\":\"unknown\"}]"));
            feed.prepare(empty);
            Tests.check(feed.downloads==0&&status(feed,"compatible.jar","Incompatible with preserved"),
                "unknown version of preserved Fabric identity cannot clear a pinned conflict");
        }
    }
    static void policyFallback(Path base)throws Exception{
        var empty=new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of());
        for(boolean reverse:List.of(false,true)){
            var target=target(base.resolve("ordered-update-"+reverse));
            try(var feed=new Feed(target,new ArrayList<>())){
                byte[] first=mod("first","1"),second=mod("second","1");
                localJar(target.mods(),reverse?"z.jar":"a.jar",first);
                localJar(target.mods(),reverse?"a.jar":"z.jar",second);
                byte[] repeated=mod("first","2");
                feed.latest("FIRST001",first,repeated);
                feed.cache.put(Resolver.MR+"version/library",feed.release("LIB00001","library","2025-01-01","1.20","fabric",
                    mod("library","1"),"[{\"dependency_type\":\"embedded\",\"project_id\":\"ONZm0H7Y\"}]"));
                feed.project("SECOND01",second,feed.release("SECOND01","pack","2025-02-01","1.20","fabric",
                    repeated,Tests.embedded("library")));
                feed.prepare(empty);
                Tests.check(feed.downloads==0&&feed.changes.isEmpty()&&status(feed,reverse?"z.jar":"a.jar","identical prohibited bytes"),
                    "recursive cross-project update exclusion before any transport "+feed.log);
            }
        }
        var target=target(base.resolve("isolated-metadata-failure"));
        try(var feed=new Feed(target,new ArrayList<>())){
            byte[] broken=mod("broken","1"),old=mod("client","1"),other=mod("other","1");
            localJar(target.mods(),"broken.jar",broken);
            localJar(target.mods(),"client.jar",old);
            localJar(target.mods(),"other.jar",other);
            feed.published.put(hash(broken),Json.parse(feed.release("BROKEN01","old","2025-01-01","1.20","fabric",
                broken,Tests.embedded("missing"))));
            feed.project("CLIENT01",old,
                feed.release("CLIENT01","bad","2025-03-01","1.20","fabric",
                    Tests.versionedJar("client","3",",\"depends\":{\"broken\":\"*\"}"),"[]"),
                feed.release("CLIENT01","good","2025-02-01","1.20","fabric",mod("client","2"),"[]"));
            feed.latest("OTHER001",other,mod("other","2"));
            OneClientTests.reject(()->feed.prepare(empty),"Incomplete public discovery");
            Tests.check(feed.changes.isEmpty()&&feed.downloads==0,
                "unresolved preserved embedding stops discovery before any transfer");
        }
    }
    // Only the catalog and HTTP responses are synthetic. Feed formats JSON
    // and payloads, but its injected lookup is never used here.
    static final class Pages extends ModUpdates {
        final List<Json> catalog=new ArrayList<>();
        final List<String> requested=new ArrayList<>(),reads=new ArrayList<>(),messages;
        final Feed data;
        PinnedDirectory.Check duringTransfer=()->{};
        Pages(Target target)throws IOException{this(target,new ArrayList<>());}
        Pages(Target target,List<String> log)throws IOException{
            super(target,"17",log::add);
            messages=log;
            data=new Feed(target,log);
        }
        String row(String project,String version,byte[] bytes,String deps)throws Exception{
            return data.release(project,version,version.equals("old")?"2025-01-01":"2025-02-01","1.20","fabric",bytes,deps);
        }
        void page(String id,String... rows){
            catalog.add(new Json(Map.of("url","https://modrinth.com/mod/"+id)));
            cache.put(MR+"project/"+id,"{\"id\":\""+id+"\"}");
            cache.put(MR+"project/"+id+"/version","["+String.join(",",rows)+"]");
        }
        @Override List<Json> discoveryCatalog(){return catalog;}
        @Override String read(String url)throws IOException{
            reads.add(url);
            if(!cache.containsKey(url))throw new IOException("Missing synthetic page "+url);
            return cache.get(url);
        }
        @Override byte[] download(String url)throws IOException{
            requested.add(url);
            duringTransfer.run();
            return data.download(url);
        }
        @Override public void close()throws IOException{data.close();super.close();}
    }
    static void productionUpdates(Path base)throws Exception{
        var empty=new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of());
        for(String mode:List.of("absent","wrong","exact","replay","embedded","missing-file","wrong-bytes")){
            var target=target(base.resolve("real-updater-"+mode));
            try(var p=new Pages(target)){
                byte[] app=mod("app","1"),next=mod("app","2"),lib=mod("lib","1");
                localJar(target.mods(),"app.jar",app);
                String deps=Tests.embedded("inside");
                if(mode.equals("replay")||mode.equals("embedded")){
                    p.cache.put(Resolver.MR+"version/evidence",p.row(Resolver.MOUSE,"evidence",next,"[]"));
                    String edge=mode.equals("replay")?Tests.requires("","evidence"):
                        "[{\"dependency_type\":\"embedded\",\"project_id\":\"aC3cM3Vq\",\"version_id\":\"evidence\"}]";
                    p.page("APP00001",p.row("APP00001","old",app,"[]"),p.row("APP00001","new",next,"[]"),
                        p.row("APP00001","proof",mod("app","3"),edge).replace("2025-02-01","2024-12-01"));
                }else{
                    byte[] inside=mod("inside","1");
                    next=Tests.versionedJar("app","2","",mode.equals("wrong-bytes")?mod("other","1"):inside);
                    p.cache.put(Resolver.MR+"version/inside",p.row("INSIDE01","inside",inside,
                        Tests.requires("LIBRARY1",mode.equals("wrong")?"wrong":"old")));
                    if(mode.equals("missing-file"))p.cache.computeIfPresent(Resolver.MR+"version/inside",
                        (key,value)->value.replace("files","missing"));
                    if(!mode.equals("absent")){
                        localJar(target.mods(),"lib.jar",lib);
                        p.page("LIBRARY1",p.row("LIBRARY1","old",lib,"[]"));
                    }
                    p.page("APP00001",p.row("APP00001","old",app,"[]"),p.row("APP00001","new",next,deps));
                }
                p.prepare(empty);
                Tests.check(p.changes.size()==(mode.equals("exact")?1:0),"nested update constraints "+mode+p.messages);
                if(mode.equals("wrong-bytes")||mode.equals("missing-file"))
                    Tests.check(p.requested.size()==(mode.equals("wrong-bytes")?1:0)&&p.messages.stream()
                        .anyMatch(m->m.contains("embedded artifact")||m.contains("missing primary JAR")),
                        "reject missing proof before transfer and contradictory bytes after inspection "+p.messages);
                if(mode.equals("replay")||mode.equals("embedded"))
                    Tests.check(p.requested.isEmpty()&&p.blockedHashes.containsKey(hash(next)),"prohibited child digest "+mode);
            }
        }
        for(boolean unknown:List.of(false,true)){
            var t=target(base.resolve("public-reverse-"+unknown));
            try(var p=new Pages(t)){
                byte[] prior=Tests.versionedJar("mousetweaks","1",unknown?",\"depends\":{\"library\":\"*\"}":"");
                byte[] inner=mod("inner","1");
                if(!unknown)prior=Tests.versionedJar("mousetweaks","1","",inner);
                localJar(t.mods(),"private-name.jar",prior);
                if(!unknown){
                    p.cache.put(Resolver.MR+"version/inner",p.row("INNER001","inner",inner,
                        Tests.requires("LIBRARY1","old")));
                    p.page(Resolver.MOUSE,p.row(Resolver.MOUSE,"old",prior,Tests.embedded("inner")));
                }
                for(String project:List.of("LIBRARY1","OTHER001")){
                    String id=project.equals("LIBRARY1")?"library":"other";
                    byte[] old=mod(id,"1");
                    localJar(t.mods(),id+".jar",old);
                    p.page(project,p.row(project,"old",old,"[]"),p.row(project,"new",mod(id,"2"),"[]"));
                }
                p.prepare(empty);
                String digest=hash(prior);
                Tests.check(p.changes.size()==1&&p.changes.getFirst().file().name().equals("other.jar")&&
                    p.messages.stream().anyMatch(s->s.contains("library.jar")&&s.contains("private-name.jar"))&&
                    p.reads.stream().noneMatch(s->s.contains(digest)||s.contains("private-name")||s.contains(t.mods().toString())),
                    "reverse constraint isolated to affected item "+p.messages);
            }
        }
        for(boolean ambiguous:List.of(false,true)){
            var cluster=target(base.resolve("reverse-evidence-"+ambiguous));
            try(var p=new Pages(cluster)){
                byte[] prior=mod("prior","1"),lib=mod("library","1"),other=mod("other","1");
                localJar(cluster.mods(),"prior.jar",prior);
                localJar(cluster.mods(),"library.jar",lib);
                localJar(cluster.mods(),"other.jar",other);
                String pin=Tests.requires("LIBRARY1","old");
                String malformed=pin.substring(0,pin.length()-1)+",{\"dependency_type\":\"unknown\",\"project_id\":\"LIBRARY1\"}]";
                p.page("SOURCE01",p.row("SOURCE01","old",prior,ambiguous?pin:malformed));
                if(ambiguous)p.page("SOURCE02",p.row("SOURCE02","old",prior,"[]"));
                p.page("LIBRARY1",p.row("LIBRARY1","old",lib,"[]"),p.row("LIBRARY1","new",mod("library","2"),"[]"));
                p.page("OTHER001",p.row("OTHER001","old",other,"[]"),p.row("OTHER001","new",mod("other","2"),"[]"));
                p.prepare(empty);
                Tests.check(p.changes.size()==1&&p.changes.getFirst().file().name().equals("other.jar")&&
                    p.messages.stream().anyMatch(s->s.contains("prior.jar")&&s.contains("unverified upstream constraints")),
                    "partial or ambiguous reverse target remains protected "+p.messages);
            }
        }
        Path data=Files.createDirectories(base.resolve("managed-preview")).toRealPath();
        Path root=Files.createDirectories(data.resolve("clusters/example"));
        Path mods=Files.createDirectory(root.resolve("mods"));
        Target t=new Target(root,"Fixture","1.20","fabric","0.16.14","17",mods,root,data,"8","","");
        byte[] protectedBytes=mod("bbe","1"),old=mod("independent","1");
        Path file=localJar(Files.createDirectories(data.resolve("metadata/packages/mods/local/imported/fixture")),
            "held.jar",protectedBytes);
        Path link=Files.createSymbolicLink(mods.resolve("held.jar"),file);
        String manifest="{\"version\":1,\"cluster_id\":8,\"entries\":[{\"path\":\"mods/held.jar\",\"hash\":\""+
            UpdateFiles.hash(file,"SHA-1")+"\"}]}";
        Path record=Files.writeString(root.resolve(".oneclient-mods.json"),manifest);
        localJar(mods,"regular.jar",old);
        try(var p=new Pages(t)){
            p.page(Resolver.BLOCKS,p.row(Resolver.BLOCKS,"old",protectedBytes,"[]"));
            p.page("REGULAR1",p.row("REGULAR1","old",old,"[]"),p.row("REGULAR1","new",mod("independent","2"),"[]"));
            p.prepare(empty);
            Tests.check(p.changes.size()==1&&p.changes.getFirst().file().name().equals("regular.jar")&&
                p.requested.equals(List.of(Tests.artifact("REGULAR1","new")))&&Files.readSymbolicLink(link).equals(file)&&
                Arrays.equals(Files.readAllBytes(file),protectedBytes)&&Files.readString(record).equals(manifest),
                "verified managed link preserved beside independent update "+p.messages);
        }
        Files.writeString(record,manifest.replace(UpdateFiles.hash(file,"SHA-1"),"0".repeat(40)));
        try(var p=new Pages(t)){
            OneClientTests.reject(()->p.prepare(empty),"OneClient hash mismatch");
            Tests.check(p.reads.isEmpty()&&p.requested.isEmpty(),"invalid managed link prevents discovery");
        }
    }
    static void discoveryFailures(Path base)throws Exception{
        var empty=new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of());
        for(String mode:List.of("offline","malformed","empty","unresolved","path","filename","uppercase","competing")){
            var target=target(base.resolve("discovery-"+mode));
            byte[] prior=mod("prior","1"),lib=mod("library","1"),other=mod("other","1");
            localJar(target.mods(),"private-source.jar",prior);
            localJar(target.mods(),"library.jar",lib);
            localJar(target.mods(),"other.jar",other);
            try(var p=new Pages(target);var installer=new Tests.SelectionPreview(target,p)){
                p.page("LIBRARY1",p.row("LIBRARY1","old",lib,"[]"),p.row("LIBRARY1","new",mod("library","2"),"[]"));
                p.page("OTHER001",p.row("OTHER001","old",other,"[]"),p.row("OTHER001","new",mod("other","2"),"[]"));
                String dep=mode.equals("unresolved")?Tests.requires("INNER001","").replace("required","embedded"):
                    Tests.requires("LIBRARY1","old");
                String row=p.row("SOURCE01","prior",prior,dep);
                String digest=hash(prior);
                row=switch(mode){
                    case "filename" -> row.replace("prior.jar","prior.zip");
                    case "uppercase" -> row.replace(digest,digest.toUpperCase(Locale.ROOT));
                    case "path","competing" -> row.replace(Tests.artifact("SOURCE01","prior"),"invalid");
                    default -> row;
                };
                p.page("SOURCE01",row);
                if(mode.equals("competing"))p.page("SOURCE02",p.row("SOURCE02","other",prior,"[]"));
                String page=Resolver.MR+"project/SOURCE01/version";
                if(mode.equals("offline"))p.cache.remove(page);
                if(mode.equals("malformed"))p.cache.put(page,"{}");
                if(mode.equals("empty"))p.cache.put(page,"[]");
                // The simulated server must still have the same pages when
                // the update resolver evicts its private response cache.
                var responses=Map.copyOf(p.cache);
                installer.add("LIBRARY1","new");
                if(Set.of("offline","malformed","empty","unresolved").contains(mode)){
                    OneClientTests.reject(()->p.prepare(empty),"Incomplete public discovery");
                    p.cache.putAll(responses);
                    OneClientTests.reject(installer::prepare,"Incomplete public discovery");
                    Tests.check(p.changes.isEmpty()&&installer.files.isEmpty()&&p.requested.isEmpty(),
                        "partial evidence prevents both plans and all transfers "+mode);
                }else{
                    p.prepare(empty);
                    Tests.check(p.unresolvedTarget(digest,"LIBRARY1")&&p.changes.size()==1&&
                        p.changes.getFirst().file().name().equals("other.jar")&&
                        p.messages.stream().anyMatch(m->m.contains("private-source.jar")&&m.contains("Public source unavailable")),
                        "inadmissible source still protects reverse target "+mode+p.messages);
                    int before=p.requested.size();
                    p.cache.putAll(responses);
                    installer.prepare();
                    Tests.check(installer.files.isEmpty()&&installer.failed.get("LIBRARY1").contains("Unverified reverse")&&
                        p.requested.size()==before,"installer enforces discarded reverse record before transfer "+mode+" "+installer.failed+" "+p.requested);
                }
                Tests.check(p.reads.stream().noneMatch(u->u.contains(digest)||u.contains("private-source")||
                    u.contains(target.mods().toString())),"no local discovery parameters "+mode);
            }
        }
    }
    static void remoteLink(Path base)throws Exception{
        Path data=Files.createDirectories(base.resolve("remote-managed")).toRealPath();
        Path root=Files.createDirectories(data.resolve("clusters/example"));
        Path mods=Files.createDirectory(root.resolve("mods"));
        Target target=new Target(root,"Fixture","1.20","fabric","0.16.14","17",mods,root,data,"8","","");
        byte[] held=mod("preserved","1"),regular=mod("regular","1");
        Path file=localJar(Files.createDirectories(data.resolve("metadata/packages/mods/modrinth/REMOTE01/private-version")),
            "private-link.jar",held);
        Path link=Files.createSymbolicLink(mods.resolve("private-link.jar"),file);
        String sha1=UpdateFiles.hash(file,"SHA-1"),sha512=hash(held);
        String manifest="""
            {"version":1,"cluster_id":8,"entries":[{"path":"mods/private-link.jar","hash":"%s"}]}
            """.formatted(sha1);
        Path record=Files.writeString(root.resolve(".oneclient-mods.json"),manifest);
        localJar(mods,"regular.jar",regular);
        var ownership=new UpdateOwnership("",false,Map.of("private-link.jar",
            new UpdateOwnership.Link(sha1,"","REMOTE01",true,false)),Map.of("private-link.jar",sha1),Map.of(),List.of());
        for(boolean linked:List.of(true,false)){
            var wrong=new UpdateOwnership("",false,linked?Map.of("private-link.jar",
                new UpdateOwnership.Link("0".repeat(40),"","REMOTE01",true,false)):Map.of(),
                linked?Map.of("private-link.jar",sha1):Map.of("regular.jar","0".repeat(40)),Map.of(),List.of());
            try(var p=new Pages(target)){
                p.prepare(wrong);
                Tests.check(p.changes.isEmpty()&&p.reads.isEmpty()&&p.requested.isEmpty()&&
                    p.messages.stream().anyMatch(m->m.contains("Contradictory OneClient hash")),"ownership before planning");
            }
        }
        for(boolean pin:List.of(false,true)){
            try(var p=new Pages(target)){
                p.page("REMOTE01",p.row("REMOTE01","old",held,pin?Tests.requires("REGULAR1","old"):"[]"),
                    p.row("REMOTE01","new",mod("preserved","2"),"[]"));
                p.page("REGULAR1",p.row("REGULAR1","old",regular,"[]"),p.row("REGULAR1","new",mod("regular","2"),"[]"));
                p.prepare(ownership);
                Tests.check(p.changes.size()==(pin?0:1)&&p.requested.equals(List.of(Tests.artifact("REGULAR1","new")))&&
                    p.messages.stream().anyMatch(m->m.contains("Verified managed link"))&&
                    (!pin||p.messages.stream().anyMatch(m->m.contains("Requires installed Modrinth project REGULAR1 old")))&&
                    p.reads.stream().allMatch(u->Set.of(Resolver.MR+"project/REMOTE01/version",
                        Resolver.MR+"project/REGULAR1/version").contains(u))&&
                    p.reads.stream().noneMatch(u->u.contains(sha1)||u.contains(sha512))&&
                    Files.readSymbolicLink(link).equals(file)&&Arrays.equals(Files.readAllBytes(file),held)&&
                    Files.readString(record).equals(manifest),"remote link preserved with reverse pin="+pin+p.messages);
            }
        }
        // Same bytes and filename, different package identity. A digest-only
        // snapshot would miss this substitution during the independent transfer.
        Path alternate=localJar(Files.createDirectories(file.getParent().resolveSibling("other-version")),
            "private-link.jar",held);
        try(var p=new Pages(target)){
            p.page("REMOTE01",p.row("REMOTE01","old",held,"[]"));
            p.page("REGULAR1",p.row("REGULAR1","old",regular,"[]"),p.row("REGULAR1","new",mod("regular","2"),"[]"));
            p.duringTransfer=()->{
                Files.delete(link);
                Files.createSymbolicLink(link,alternate);
            };
            OneClientTests.reject(()->p.prepare(ownership),"Managed cluster changed during preview");
            Tests.check(p.changes.isEmpty()&&Files.readSymbolicLink(link).equals(alternate)&&
                p.requested.equals(List.of(Tests.artifact("REGULAR1","new"))),"link retarget clears pending changes");
        }
        try(var p=new Pages(target)){
            p.page("REMOTE01",p.row("REMOTE01","old",held,"[]"));
            p.page("REGULAR1",p.row("REGULAR1","old",regular,"[]"),p.row("REGULAR1","new",mod("regular","2"),"[]"));
            p.prepare(ownership);
            Tests.check(p.changes.size()==1,"late retarget must start from a valid preview");
            Files.delete(link);
            Files.createSymbolicLink(link,file);
            OneClientTests.reject(p::verifyManagedProof,"Managed cluster changed after preview");
            Tests.check(p.changes.isEmpty(),"stale managed proof clears proposals");
        }
        Files.writeString(record,manifest.replace(sha1,"0".repeat(40)));
        try(var p=new Pages(target)){
            OneClientTests.reject(()->p.prepare(ownership),"OneClient hash mismatch");
            Tests.check(p.reads.isEmpty()&&p.requested.isEmpty()&&p.changes.isEmpty(),"remote integrity before discovery");
        }
    }
    static void privateSources(Path base)throws Exception{
        var target=target(base.resolve("private-jar"));
        byte[] privateBytes=mod("not_public","1");
        String personal=hash(privateBytes);
        localJar(target.mods(),"private-name.jar",privateBytes);
        List<String> requests=new ArrayList<>(),log=new ArrayList<>();
        var owner=new UpdateOwnership("",false,Map.of("private-name.jar",
            new UpdateOwnership.Link(ManagedJars.hash(privateBytes,"SHA-1"),"","AtOSAunf",true,false)),Map.of(),Map.of(),List.of());
        boolean[] consulted={false};
        try(var updates=new ModUpdates(target,"17",log::add){
            @Override List<Json> discoveryCatalog(){consulted[0]=true;return List.of();}
            @Override String read(String url){throw new AssertionError("Local information reached metadata transport");}
            @Override byte[] download(String url){throw new AssertionError("Private update");}
        }){
            OneClientTests.reject(()->updates.prepare(owner),"empty public catalog");
            Tests.check(consulted[0]&&log.stream().noneMatch(line->line.startsWith("UNKNOWN")),
                "empty catalog must be reached after successful inspection "+log);
            Tests.check(updates.changes.isEmpty()&&Arrays.equals(privateBytes,Files.readAllBytes(target.mods().resolve("private-name.jar"))),
                "local project hint cannot authorize an upstream lookup");
        }
        try(var feed=new Feed(target,log)){
            byte[] pub=mod("public_mod","1");
            String sha=hash(pub);
            String json=feed.release("AtOSAunf","PUBLIC01","2025-01-01","1.20","fabric",pub,"[]");
            var resolver=new Resolver("1.20","fabric"){
                @Override String read(String url){requests.add(url);return "["+json+"]";}
            };
            var inventory=List.of(new Json(Map.of("url","https://modrinth.com/mod/AtOSAunf","sha512",sha,"bundleVersion","PUBLIC01")));
            Tests.check(resolver.publicSources(List.of(personal),inventory).isEmpty()&&requests.equals(List.of(Resolver.MR+"project/AtOSAunf/version")),"fixed public scan only");
            var verified=resolver.publicSources(List.of(personal,sha),inventory);
            Tests.check(verified.keySet().equals(Set.of(sha))&&requests.size()==2&&new HashSet<>(requests).equals(Set.of(Resolver.MR+"project/AtOSAunf/version")),
                "same public request for mixed private and public content");
            resolver.publicSources(List.of(sha),inventory);
            Tests.check(requests.size()==3&&new HashSet<>(requests).size()==1,"no hash or path enters discovery");
        }
        try(var pages=new Pages(target);var t=new Tests.SelectionPreview(target,pages)){
            pages.page("ADDON001",pages.row("ADDON001","addon",
                Tests.jar("addon",",\"depends\":{\"not_public\":\"*\"}"),"[]"));
            t.add("ADDON001","");
            t.prepare();
            Tests.check(t.files.isEmpty()&&t.failed.get("ADDON001").contains("unsafe provider")&&
                pages.reads.stream().allMatch(u->u.equals(Resolver.MR+"project/ADDON001")||
                    u.equals(Resolver.MR+"project/ADDON001/version")),"private provider unavailable");
        }
    }
    static void run(Path base)throws Exception{
        var competing=new UpdateOwnership.Link("","","OWNER001",true,false)
            .competing(new UpdateOwnership.Link("","","OWNER002",true,false));
        Tests.check(competing.ambiguous()&&competing.project().isBlank()&&
            competing.projects().equals(Set.of("OWNER001","OWNER002")),"competing enabled ownership stays evidence only");
        privateSources(base);
        productionUpdates(base);
        discoveryFailures(base);
        remoteLink(base);
        policyFallback(base);
        policyGraph(base);
        blockedUpdates(base);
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
        Path cacheLink=Files.createLink(base.resolve("cache-original.jar"),original);
        Path disabled=localJar(mods,"sleeping.jar.disabled",mod("sleeping","1.0"));
        var statuses=new ArrayList<String>();
        try(var feed=new Feed(target,statuses)){
            feed.latest("OUTSIDE1",old,next);
            feed.latest("SECOND01",other,otherNext);
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.changes.size()==2&&status(feed,"renamed.jar","1.0.0 → 1.1.0"),"outside-catalog update and version preview");
            Tests.check(Files.mismatch(original,cacheLink)==-1&&Arrays.equals(Files.readAllBytes(original),old),"preview leaves original and original hard link intact");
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
            Tests.check(Arrays.equals(Files.readAllBytes(cacheLink),old)&&Arrays.equals(Files.readAllBytes(backup.resolve("originals/renamed.jar")),old),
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
            feed.payload.put(Tests.artifact("BADHASH1","new"),new byte[]{42});
            feed.latest("SAMEVER1",sameVersion,Tests.versionedJar("same","1.0",",\"name\":\"Different build\""));
            feed.latest("LIBRARY1",pin,mod("library","2.0"));
            feed.project("TWINHASH",hashTwin,feed.release("TWINHASH","second-old","2025-01-02","1.20","fabric",hashTwin,"[]"));
            var owner=new UpdateOwnership("",true,Map.of("managed.jar",new UpdateOwnership.Link(ManagedJars.hash(managed,"SHA-1"),"fixture-bundle","",true,false)),Map.of(),Map.of(),List.of());
            feed.prepare(owner);
            Tests.check(feed.changes.isEmpty(),"all negative fixture files preserved "+feed.log);
            Tests.check(status(feed,"dup-A.jar","Ambiguous")&&status(feed,"dup-B.jar","Ambiguous"),"duplicates skipped "+feed.log);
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
            feed.prepare(new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of()));
            Tests.check(feed.changes.isEmpty()&&feed.downloads==0&&status(feed,"broken.jar","UNKNOWN"),"uninspectable active JAR blocks unsafe updates");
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
            feed.latest("FIXTURE1",original,replacement);
            feed.latest("MANAGED2",managed,mod("managed","2.0"));
            feed.latest("OVERRIDE",override,mod("override","2.0"));
            feed.latest("WANTED01",wanted,mod("wanted","2.0"));
            feed.preview();
            Tests.check(feed.changes.size()==1&&Arrays.equals(Files.readAllBytes(jar),original),"registered OneClient preview is read-only");
            Tests.check(status(feed,"bundle.jar","OneClient bundle")&&status(feed,"override.jar","override lock")&&
                status(feed,"wanted.jar","Required by added modpack")&&feed.downloads==1,
                "managed ownership blocks candidate downloads");
            OneClientTests.reject(feed::apply,"Replacement disabled");
            Tests.check(Arrays.equals(Files.readAllBytes(jar),original)&&Arrays.equals(Files.readAllBytes(managedJar),managed)&&
                Arrays.equals(Files.readAllBytes(overrideJar),override)&&Arrays.equals(Files.readAllBytes(wantedJar),wanted),
                "preview leaves all files unchanged");
        }
        System.out.println("PASS isolated OneClient preview");
    }
}
