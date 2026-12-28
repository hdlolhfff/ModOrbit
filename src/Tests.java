import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class Tests extends Installer{
    static int checks;
    static void check(boolean result,String label){
        if(!result)throw new AssertionError(label);
        checks++;
    }
    interface Action{void run()throws Exception;}
    static void blocked(Action a,String label)throws Exception{
        try{a.run();throw new AssertionError(label);}catch(IOException expected){checks++;}
    }
    @Override void checkLauncher()throws IOException{} // Synthetic targets have no launcher.
    final Map<String,Json> existingMetadata=new HashMap<>();
    @Override Map<String,Json> lookup(List<String> hashes){
        Map<String,Json> results=new HashMap<>();
        for(String hash:hashes){
            Json stub=new Json(Map.of("project_id","fixture"+hash.substring(0,10),"id","original",
                "files",List.of(Map.of("hashes",Map.of("sha512",hash))),"dependencies",List.of()));
            results.put(hash,existingMetadata.getOrDefault(hash,stub));
        }
        return results;
    }
    @Override String read(String url)throws IOException{
        if(!cache.containsKey(url))throw new IOException("No synthetic metadata "+url);
        return cache.get(url);
    }
    Tests(Target target)throws IOException{
        super(target,"1.20","fabric",s->{});
        javaVersion="17";loaderVersion="0.16.14";
    }
    Tests(Path dir)throws IOException{
        super(dir,"1.20","fabric",s->{});
        javaVersion="17";loaderVersion="0.16.14";
    }
    Map<String,byte[]> payload=new HashMap<>();
    byte[] download(FileSpec f){return payload.get(f.id());}
    static byte[] jar(String id,String fields,byte[]... nested)throws IOException{
        return versionedJar(id,"1.0.0",fields,nested);
    }
    static byte[] versionedJar(String id,String version,String fields,byte[]... nested)throws IOException{
        var bytes=new ByteArrayOutputStream();
        try(var z=new ZipOutputStream(bytes)){
            var children=new StringJoiner(",","[","]");
            for(int i=0;i<nested.length;i++)children.add("{\"file\":\"lib"+i+".jar\"}");
            String extra=nested.length==0?"":",\"jars\":"+children;
            z.putNextEntry(new ZipEntry("fabric.mod.json"));
            z.write(("{\"schemaVersion\":1,\"id\":\""+id+"\",\"version\":\""+version+"\""+fields+extra+"}").getBytes(UTF_8));
            for(int i=0;i<nested.length;i++){z.putNextEntry(new ZipEntry("lib"+i+".jar"));z.write(nested[i]);}
        }
        return bytes.toByteArray();
    }
    void installedFixture(String project,String version,byte[] bytes)throws Exception{
        String hash=digest(bytes,128);
        existingMetadata.put(hash,new Json(Map.of("project_id",project,"id",version,
            "files",List.of(Map.of("hashes",Map.of("sha512",hash))),"dependencies",List.of())));
    }
    void offer(String id,byte[] bytes,Need... deps)throws Exception{
        files.put(id,new FileSpec(id,"r1",id+".jar",artifact(id,"r1"),digest(bytes,128),List.of(deps),List.of()));
        payload.put(id,bytes);
    }
    static String artifact(String project,String version){
        return "https://cdn.modrinth.com/data/"+project+"/versions/"+version+"/fixture.jar";
    }
    static void blockedDownloads(Path base)throws Exception{
        var resolver=new Resolver("1.20","fabric"){
            @Override String read(String url){
                if(!cache.containsKey(url))throw new AssertionError("Unexpected metadata request "+url);
                return cache.get(url);
            }
        };
        resolver.cache.put(MR+"project/BBE","{\"id\":\"ONZm0H7Y\",\"slug\":\"bbe\"}");
        for(String slug:List.of("mouse-tweaks","MouseTweaks","better-block-entities"))
            resolver.cache.put(MR+"project/"+slug,"{\"id\":\""+(slug.startsWith("better")?BLOCKS:MOUSE)+"\",\"slug\":\""+slug+"\"}");
        var unrelated=new Resolver("1.20","fabric"){
            @Override String read(String url){
                if(!url.equals(MR+"project/bbe"))throw new AssertionError(url);
                return "{\"id\":\"OTHER123\",\"slug\":\"bbe\"}";
            }
        };
        check(unrelated.canonical("bbe").equals("OTHER123"),"unrelated canonical project with ambiguous slug");
        check(blockedName("bbe").isEmpty()&&fabricProject("bbe").equals(BLOCKS)&&
            fabricProject("better-block-entities").isEmpty(),"ownership, Fabric and input namespaces");
        resolver.cache.put(MR+"project/bbe","{\"id\":\"ONZm0H7Y\",\"slug\":\"bbe\"}");
        for(String key:List.of("aC3cM3Vq","ONZm0H7Y","mouse-tweaks","MouseTweaks","Mouse Tweaks",
                               "BBE","better-block-entities","Better Block Entities")){
            OneClientTests.reject(()->resolver.resolve(key,"pinned"),"Download blocked");
            resolver.add(key,"");resolver.settleSelections();
            check(resolver.files.isEmpty()&&resolver.failed.get(key).contains("Download blocked"),"skip "+key);
        }
        resolver.aliases.put("cached","ONZm0H7Y");
        OneClientTests.reject(()->resolver.resolve("cached",""),"Better Block Entities");
        resolver.cache.put(MR+"project/another","{\"id\":\"aC3cM3Vq\",\"slug\":\"another\"}");
        OneClientTests.reject(()->resolver.resolve("another",""),"Mouse Tweaks");
        var eligible=inventory().stream().map(Resolver::id).toList();
        check(eligible.contains("AtOSAunf")&&Collections.disjoint(eligible,List.of("aC3cM3Vq","ONZm0H7Y")),
            "All retains Optimized Block Entities");
        for(String group:List.of("All","FPS","QoL")){
            var selected=new Resolver("1.20","fabric"){
                @Override FileSpec resolve(String id,String pin){
                    if(!blockedName(id).isEmpty())throw new AssertionError("Blocked resolution "+id);
                    return new FileSpec(id,"v",id+".jar",artifact(id,"v"),"a".repeat(128),List.of(),List.of());
                }
            };
            for(Json row:selection(List.of(group)))selected.add(id(row),"");
            selected.settleSelections();
            var expected=switch(group){
                case "FPS" -> Set.of("ONZm0H7Y");
                case "QoL" -> Set.of("aC3cM3Vq");
                default -> Set.of("aC3cM3Vq","ONZm0H7Y");
            };
            check(selected.failed.keySet().equals(expected)&&selected.failed.values().stream().allMatch(s->s.contains("Download blocked"))&&
                (group.equals("QoL")||selected.files.containsKey("AtOSAunf")),"explicit skips in "+group);
        }
        for(String key:List.of("bbe-plus","mouse-tweaks-extra","mousetweaks2","ac3cm3vq","obe"))
            check(blockedName(key).isEmpty(),"distinct identity "+key);
        resolver.cache.put(MR+"version/pin","{\"project_id\":\"ONZm0H7Y\",\"id\":\"pin\"}");
        var deps=resolver.dependencies(Json.parse("""
            {"dependencies":[{"dependency_type":"required","version_id":"pin"},
             {"dependency_type":"optional","project_id":"aC3cM3Vq"},
             {"dependency_type":"incompatible","project_id":"bbe"}]}
            """));
        check(deps.required().equals(List.of(new Need("ONZm0H7Y","pin")))&&deps.incompatible().size()==1,
            "only required dependencies trigger policy");
        OneClientTests.reject(()->resolver.checkRequirements(deps.required()),"Required dependency blocked");
        resolver.cache.put(MR+"version/pin","{\"project_id\":\"safe\",\"id\":\"different\"}");
        OneClientTests.reject(()->resolver.dependencies(Json.parse(
            "{\"dependencies\":[{\"dependency_type\":\"required\",\"version_id\":\"pin\"}]}")),"Dependency version mismatch");
        OneClientTests.reject(()->resolver.dependencies(Json.parse(
            "{\"dependencies\":[{\"dependency_type\":\"embedded\",\"file_name\":\"unknown.jar\"}]}")),"Missing or unsafe project ID");
        OneClientTests.reject(()->checkArtifact("safe","r1",artifact("safe","%2e%2e")),"Unverified");
        OneClientTests.reject(()->checkArtifact("safe","r1",artifact("safe","r2")),"Artifact version mismatch");
        OneClientTests.reject(()->releaseRedirect(artifact("aC3cM3Vq","r1")),"Untrusted GitHub redirect");
        OneClientTests.reject(()->releaseRedirect("https://release-assets.githubusercontent.com@cdn.modrinth.com/asset"),"Untrusted GitHub redirect");
        check(releaseRedirect("https://release-assets.githubusercontent.com/asset?sig=fixture").getPath().equals("/asset"),
            "single GitHub asset redirect allowed");
        Path root=base.resolve("blocked-downloads"),mods=Files.createDirectories(root.resolve("mods"));
        byte[] old=jar("mousetweaks","");
        Path existingJar=Files.write(mods.resolve("renamed.jar"),old);
        check(inspect(existingJar).contentProjects().contains(MOUSE),"renamed ordinary archive inspected");
        byte[] wrapped=jar("host","",old);
        check(inspect(wrapped).nested().getFirst().hash().equals(digest(old,128)),
            "nested archive inspected with independent count and byte limits");
        try(var t=new Tests(root){
            int downloads;
            @Override byte[] download(FileSpec f){downloads++;return super.download(f);}
        }){
            t.offer("aC3cM3Vq",old);
            t.offer("repacked",old);
            t.files.put("conflict",new FileSpec("conflict","r1","conflict.jar",artifact("conflict","r1"),
                "a".repeat(128),List.of(),List.of(new Need(MOUSE,""))));
            t.offer("needs",jar("needs",""),new Need(BLOCKS,""));
            t.offer("outer",jar("outer",""),new Need("needs",""));
            t.files.put("safe",new FileSpec("safe","r1","safe.jar",artifact("ONZm0H7Y","r1"),
                "a".repeat(128),List.of(),List.of()));
            t.prepare();
            check(t.downloads==0&&t.files.isEmpty()&&t.failed.size()==6&&
                t.failed.get("conflict").contains("Incompatible with preserved")&&
                t.failed.get("repacked").contains("identical prohibited bytes")&&
                t.failed.get("outer").contains("Better Block Entities")&&t.failed.get("safe").contains("Download blocked"),
                "no transport for blocked project, transitive dependents or substituted URL");
        }
        try(var t=new Tests(root)){
            t.offer("consumer",jar("consumer",",\"depends\":{\"mousetweaks\":\"*\"}"));
            t.offer("wrapper",jar("wrapper","",jar("bbe","")));
            t.offer("serverwrapper",jar("serverwrapper","",jar("serverlib",",\"environment\":\"server\"",
                jar("bbe",",\"environment\":\"server\""))));
            t.offer("alias",jar("alias",",\"provides\":[\"bbe\"]"));
            t.offer("AtOSAunf",jar("obe",""));
            t.prepare();t.install();
            check(t.failed.get("consumer").contains("Required dependency blocked")&&
                t.failed.get("wrapper").contains("Better Block Entities")&&t.failed.get("serverwrapper").contains("Better Block Entities"),
                "manifest-only dependency and nested content rejected regardless of environment");
            check(Arrays.equals(old,Files.readAllBytes(existingJar))&&Files.exists(mods.resolve("AtOSAunf.jar"))&&
                !Files.exists(mods.resolve("consumer.jar"))&&!Files.exists(mods.resolve("wrapper.jar"))&&
                !Files.exists(mods.resolve("serverwrapper.jar"))&&Files.exists(mods.resolve("alias.jar")),
                "preserve original and allow unrelated compatibility provider");
        }
        Path chain=Files.createDirectories(base.resolve("preserved-chain/mods"));
        Files.write(chain.resolve("first.jar"),jar("first",",\"depends\":{\"bbe\":\"*\"},\"provides\":[\"bridge\"]"));
        Files.write(chain.resolve("second.jar"),jar("second",",\"depends\":{\"bridge\":\"*\"}"));
        try(var t=new Tests(chain.getParent())){
            t.offer("third",jar("third",",\"depends\":{\"second\":\"*\"}"));
            t.prepare();t.install();
            check(t.failed.get("third").contains("unsafe provider")&&!Files.exists(chain.resolve("third.jar")),
                "transitive installed provider including compatibility alias");
        }
        redirects();
        resolutionPolicy(base);
        recursivePolicy(base);
        productionSelections(base);
        reselection(base);
        providerPolicy(base);
    }
    // Only the remote responses are synthetic. Exercise production selection,
    // metadata matching, payload checks, staging and the actual provider graph.
    static final class SelectionPreview extends Installer{
        final UpdateTests.Pages pages;
        SelectionPreview(Target target,UpdateTests.Pages pages)throws IOException{
            super(target.mods().getParent(),"1.20","fabric",message->{});
            this.pages=pages;javaVersion="17";loaderVersion="0.16.14";
        }
        @Override List<Json> discoveryCatalog(){return pages.catalog;}
        @Override String read(String url)throws IOException{return pages.read(url);}
        @Override byte[] transfer(String url)throws IOException{return pages.download(url);}
    }
    static String requires(String project,String pin){
        return "[{\"dependency_type\":\"required\",\"project_id\":\""+project+"\",\"version_id\":\""+pin+"\"}]";
    }
    static void productionSelections(Path base)throws Exception{
        List<String> firstReads=null;
        for(boolean reverse:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("canonical-roots-"+reverse));
            try(var pages=new UpdateTests.Pages(target);var preview=new SelectionPreview(target,pages)){
                pages.page("PINNED01",pages.row("PINNED01","one",jar("pin",""),requires("SPEC0001","")),
                    pages.row("PINNED01","two",versionedJar("pin","2",""),"[]"));
                pages.cache.put(MR+"project/shortpin","{\"id\":\"PINNED01\",\"slug\":\"shortpin\"}");
                preview.add(reverse?"shortpin":"PINNED01",reverse?"two":"");
                preview.add(reverse?"PINNED01":"shortpin",reverse?"":"two");
                check(pages.reads.isEmpty(),"root collection cannot discover speculative dependencies");
                preview.prepare();
                check(pages.reads.stream().noneMatch(u->u.contains("SPEC0001"))&&
                    (firstReads==null||firstReads.equals(pages.reads)),"canonical request permutations discover identical metadata");
                firstReads=List.copyOf(pages.reads);
                check(preview.files.size()==1&&preview.files.get("PINNED01").version().equals("two")&&
                    pages.requested.equals(List.of(artifact("PINNED01","two"))),"exact pin wins in both orders");
            }
            target=UpdateTests.target(base.resolve("child-evidence-"+reverse));
            try(var pages=new UpdateTests.Pages(target);var preview=new SelectionPreview(target,pages)){
                byte[] stolen=jar("renamed","");
                String id=reverse?BLOCKS:MOUSE;
                pages.cache.put(MR+"version/evidence",pages.row(id,"evidence",stolen,"[]"));
                String edge=reverse?"[{\"dependency_type\":\"embedded\",\"project_id\":\""+id+"\",\"version_id\":\"evidence\"}]":
                    requires("","evidence");
                pages.page("DECL0001",pages.row("DECL0001","parent",jar("parent",""),edge));
                pages.page("COPY0001",pages.row("COPY0001","copy",stolen,"[]"));
                preview.add(reverse?"DECL0001":"COPY0001","");
                preview.add(reverse?"COPY0001":"DECL0001","");
                preview.prepare();
                check(preview.files.isEmpty()&&pages.requested.isEmpty()&&preview.blockedHashes.containsKey(digest(stolen,128)),
                    "retain actual prohibited child digest before any payload");
            }
        }
        for(String mode:List.of("absent","wrong","exact")){
            var target=UpdateTests.target(base.resolve("installed-nested-"+mode));
            try(var pages=new UpdateTests.Pages(target);var preview=new SelectionPreview(target,pages)){
                byte[] inside=jar("inside","");
                pages.cache.put(MR+"version/inside",pages.row("INSIDE01","inside",inside,requires("LIBRARY1","exact")));
                pages.page("PARENT01",pages.row("PARENT01","parent",jar("parent","",inside),embedded("inside")));
                if(mode.equals("absent"))pages.page("LIBRARY1");
                else pages.page("LIBRARY1",pages.row("LIBRARY1",mode,jar("lib",""),"[]"));
                preview.add("PARENT01","");
                preview.prepare();
                if(mode.equals("exact")){
                    check(preview.files.keySet().equals(Set.of("PARENT01","LIBRARY1"))&&
                        preview.files.get("PARENT01").needs().equals(List.of(new Need("LIBRARY1","exact"))),
                        "nested external pin reaches commit graph");
                }else check(preview.files.isEmpty()&&pages.requested.isEmpty(),"unavailable nested pin "+mode);
            }
        }
        var target=UpdateTests.target(base.resolve("deep-policy-fallback"));
        try(var pages=new UpdateTests.Pages(target);var preview=new SelectionPreview(target,pages)){
            pages.page("LEAF0001",pages.row("LEAF0001","denied",jar("denied",""),requires(MOUSE,"")));
            pages.page("MIDDLE01",pages.row("MIDDLE01","mid",jar("mid",""),requires("LEAF0001","denied")));
            pages.page("PARENT01",pages.row("PARENT01","dependent",jar("parent",""),requires("MIDDLE01","")),
                pages.row("PARENT01","safe",versionedJar("parent","2",""),"[]"));
            preview.add("PARENT01","");
            preview.prepare();
            check(preview.files.keySet().equals(Set.of("PARENT01"))&&pages.requested.equals(List.of(artifact("PARENT01","safe"))),
                "policy classification survives pinned preflight and removes superseded dependencies");
        }
    }
    static void reselection(Path base)throws Exception{
        for(boolean reuse:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("late-pin-"+reuse));
            byte[] one=versionedJar("library","1",""),two=versionedJar("library","2","");
            Path original=target.mods().resolve("one.jar");
            if(reuse)Files.write(original,one);
            try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
                pages.page("ALIB0001",pages.row("ALIB0001","one",one,"[]"),pages.row("ALIB0001","two",two,"[]"));
                // The first app release fails only after payload inspection. Its fallback
                // introduces the exact pin after ALIB0001 was already staged or reused.
                pages.page("ZAPP0001",pages.row("ZAPP0001","bad",jar("app","",jar("bbe","")),"[]"),
                    pages.row("ZAPP0001","good",jar("app",""),requires("ALIB0001","two")));
                t.add("ZAPP0001","");t.add("ALIB0001","");
                t.prepare();
                check(pages.requested.indexOf(artifact("ZAPP0001","bad"))==(reuse?0:1)&&
                    pages.requested.contains(artifact("ALIB0001","two"))!=reuse&&!t.reused.contains("ALIB0001"),
                    "late pin rechecks identity before any replacement download "+pages.requested);
                if(reuse){
                    check(t.files.isEmpty()&&t.inspected.isEmpty()&&t.names.contains("one.jar")&&
                        Arrays.equals(Files.readAllBytes(original),one),"preserved original cannot masquerade as new pin");
                }else{
                    check(t.files.size()==2&&t.files.get("ALIB0001").version().equals("two")&&
                        t.inspected.get("ALIB0001").meta().str("version").equals("2")&&!t.names.contains("one.jar"),
                        "old reservation and inspected release invalidated");
                    t.install();
                    check(Files.notExists(original)&&Arrays.equals(Files.readAllBytes(target.mods().resolve("two.jar")),two)&&
                        Files.isRegularFile(target.mods().resolve("good.jar")),"only exact release reaches publication");
                }
            }
        }
        var target=UpdateTests.target(base.resolve("unresolved-embedded"));
        try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
            pages.page("OUTER001",pages.row("OUTER001","opaque",jar("outer",""),
                requires("INNER001","").replace("required","embedded")));
            t.add("OUTER001","");
            t.prepare();
            check(t.files.isEmpty()&&pages.requested.isEmpty()&&t.failed.get("OUTER001").contains("Unresolved embedded"),
                "project alone cannot establish embedded identity");
        }
    }
    static class PolicyFixture extends Tests{
        final UpdateTests.Feed feed;
        final List<String> transferred=new ArrayList<>();
        PolicyFixture(Target target)throws IOException{
            super(target.mods().getParent());
            feed=new UpdateTests.Feed(target,new ArrayList<>());
        }
        String release(String project,String version,byte[] bytes,String deps)throws Exception{
            return feed.release(project,version,"2025-01-01","1.20","fabric",bytes,deps);
        }
        void page(String project,String... rows){
            aliases.put(project,project);
            // Distinct publication dates make the intended fallback order explicit.
            for(int i=0;i<rows.length;i++)rows[i]=rows[i].replace("2025-01-01",
                java.time.LocalDate.of(2025,2,1).minusDays(i).toString());
            cache.put(MR+"project/"+project+"/version","["+String.join(",",rows)+"]");
        }
        @Override byte[] download(FileSpec f){
            transferred.add(f.url());
            if(!feed.payload.containsKey(f.url()))throw new AssertionError("Unexpected payload "+f.url());
            return feed.payload.get(f.url());
        }
        @Override public void close()throws IOException{feed.close();super.close();}
    }
    static String embedded(String pin){
        return "[{\"dependency_type\":\"embedded\",\"version_id\":\""+pin+"\"}]";
    }
    static void recursivePolicy(Path base)throws Exception{
        String blocked="[{\"dependency_type\":\"embedded\",\"project_id\":\"ONZm0H7Y\"}]";
        for(boolean reverse:List.of(false,true)){
            try(var t=new PolicyFixture(UpdateTests.target(base.resolve("nested-order-"+reverse)))){
                byte[] same=jar("package_mod","",jar("bbe",""));
                t.cache.put(MR+"version/mid",t.release("MIDDLE01","mid",jar("middle",""),embedded("leaf")));
                t.cache.put(MR+"version/leaf",t.release("LEAF0001","leaf",jar("leaf",""),blocked));
                String hidden=t.release("PARENT01","hidden",same,embedded("mid"));
                String relabel=t.release("PARENT01","relabel",same,"[]");
                t.page("PARENT01",reverse?relabel:hidden,reverse?hidden:relabel);
                t.page("COPY0001",t.release("COPY0001","copy",same,"[]"));
                t.add(reverse?"PARENT01":"COPY0001","");
                t.add(reverse?"COPY0001":"PARENT01","");
                t.prepare();
                check(t.transferred.isEmpty()&&t.files.isEmpty()&&t.failed.keySet().containsAll(List.of("PARENT01","COPY0001")),
                    "nested evidence prevents same and cross-project digest replay in either order "+t.failed);
            }
            try(var t=new PolicyFixture(UpdateTests.target(base.resolve("pin-order-"+reverse)))){
                t.page("PINNED01",t.release("PINNED01","one",jar("pin",""),"[]"),
                    t.release("PINNED01","two",versionedJar("pin","2",""),"[]"));
                t.cache.put(MR+"project/shortpin","{\"id\":\"PINNED01\",\"slug\":\"shortpin\"}");
                t.add(reverse?"shortpin":"PINNED01",reverse?"two":"one");
                t.add(reverse?"PINNED01":"shortpin",reverse?"one":"two");
                t.add("PINNED01","");
                t.prepare();
                check(t.files.isEmpty()&&t.transferred.isEmpty()&&t.failed.get("PINNED01").contains("Conflicting"),
                    "canonical and alias pin conflict is sticky "+reverse);
            }
        }
        try(var t=new PolicyFixture(UpdateTests.target(base.resolve("metadata-cycle")))){
            t.cache.put(MR+"version/loop",t.release("LOOP0001","loop",jar("loop",""),embedded("loop")));
            t.page("ROOT0001",t.release("ROOT0001","cycle",jar("outer",""),embedded("loop")));
            t.add("ROOT0001","");
            t.prepare();
            check(t.transferred.isEmpty()&&t.failed.get("ROOT0001").contains("cycle"),"embedded cycle stops before transfer");
            for(int i=0;i<10;i++)t.cache.put(MR+"version/d"+i,t.release("DEEP0001","d"+i,jar("deep",""),embedded("d"+(i+1))));
            OneClientTests.reject(()->t.dependencies(Json.parse("{\"dependencies\":"+embedded("d0")+"}")),"limit exceeded");
        }
        try(var t=new PolicyFixture(UpdateTests.target(base.resolve("manifest-policy-fallback")))){
            t.page("OUTER001",t.release("OUTER001","bad",jar("outer","",jar("bbe","")),"[]"),
                t.release("OUTER001","good",jar("outer",""),"[]"));
            t.add("OUTER001","");t.prepare();
            check(t.transferred.equals(List.of(artifact("OUTER001","bad"),artifact("OUTER001","good")))&&
                t.files.get("OUTER001").version().equals("good"),"undisclosed nested identity found after transfer, safe fallback");
        }
        try(var t=new PolicyFixture(UpdateTests.target(base.resolve("metadata-fallback")))){
            byte[] same=jar("valid","");
            t.page("FALL0001",t.release("FALL0001","invalid",jar("invalid",""),embedded("missing")),
                t.release("FALL0001","requires",same,"[{\"dependency_type\":\"required\",\"project_id\":\"aC3cM3Vq\"}]"),
                t.release("FALL0001","safe",same,"[]"));
            t.add("FALL0001","");t.prepare();
            check(t.transferred.equals(List.of(artifact("FALL0001","safe")))&&t.files.size()==1,
                "external requirement does not identify embedded bytes");
        }
        try(var t=new PolicyFixture(UpdateTests.target(base.resolve("missing-policy-provider")))){
            t.page("DENIED01",t.release("DENIED01","v",jar("denied",""),blocked));
            t.page("PARENT01",t.release("PARENT01","dependent",jar("parent",""),
                "[{\"dependency_type\":\"required\",\"project_id\":\"DENIED01\"}]"),
                t.release("PARENT01","clean",versionedJar("parent","1.0",""),"[]"));
            t.add("PARENT01","");
            t.prepare();
            check(t.transferred.equals(List.of(artifact("PARENT01","clean")))&&t.files.size()==1,
                "policy failure of unpinned child selects independent parent before transfer");
        }
    }
    static void providerPolicy(Path base)throws Exception{
        var target=UpdateTests.target(base.resolve("provider-graph"));
        byte[] first=jar("first",""),second=jar("second",",\"depends\":{\"first\":\"*\"}");
        Files.write(target.mods().resolve("first.jar"),first);
        Files.write(target.mods().resolve("second.jar"),second);
        try(var t=new PolicyFixture(target)){
            t.existingMetadata.put(digest(first,128),Json.parse(t.release("FIRST001","installed",first,
                "[{\"dependency_type\":\"required\",\"project_id\":\"aC3cM3Vq\"}]")));
            t.page("THIRD001",t.release("THIRD001","bad",jar("third",",\"depends\":{\"second\":\"*\"}"),"[]"),
                t.release("THIRD001","safe",jar("third",""),"[]"));
            t.add("THIRD001","");t.prepare();t.install();
            check(t.files.get("THIRD001").version().equals("safe")&&t.transferred.size()==2&&
                Arrays.equals(first,Files.readAllBytes(target.mods().resolve("first.jar")))&&
                Arrays.equals(second,Files.readAllBytes(target.mods().resolve("second.jar"))),
                "installed upstream-only edge propagates through Fabric and triggers graph fallback");
        }
        for(String pin:List.of("other","installed","unknown")){
            var conflict=UpdateTests.target(base.resolve("installed-pin-"+pin));
            byte[] previous=jar("bbe","");
            Files.write(conflict.mods().resolve("prior.jar"),previous);
            try(var t=new PolicyFixture(conflict)){
                String sha=digest(previous,128);
                t.existingMetadata.put(sha,pin.equals("unknown")?new Json(null):Json.parse(t.release(BLOCKS,"installed",previous,"[]")));
                t.page("PLUGIN01",t.release("PLUGIN01","v",jar("plugin",""),
                    "[{\"dependency_type\":\"incompatible\",\"project_id\":\"ONZm0H7Y\",\"version_id\":\""+pin+"\"}]"));
                t.add("PLUGIN01","");t.prepare();
                check(t.transferred.size()==(pin.equals("other")?1:0)&&t.files.size()==t.transferred.size(),
                    "preserved conflict checks verified version "+pin);
            }
        }
        var aliases=UpdateTests.target(base.resolve("compatible-alias"));
        Files.write(aliases.mods().resolve("alternative.jar"),jar("unrelated",",\"provides\":[\"bbe\"]"));
        try(var t=new Tests(aliases.mods().getParent())){
            t.offer("consumer",jar("consumer",",\"depends\":{\"bbe\":\"*\"}"));
            t.prepare();
            check(t.files.containsKey("consumer"),"verified unrelated compatibility alias satisfies Fabric requirement");
        }
        Files.write(aliases.mods().resolve("original.jar"),jar("bbe",""));
        try(var t=new Tests(aliases.mods().getParent())){
            t.offer("consumer",jar("consumer",",\"depends\":{\"bbe\":\"*\"}"));
            t.prepare();
            check(t.files.isEmpty()&&t.failed.get("consumer").contains("unsafe provider"),
                "competing safe compatibility claim cannot hide actual excluded provider");
        }
        var cycle=UpdateTests.target(base.resolve("cyclic-providers"));
        Files.write(cycle.mods().resolve("left.jar"),jar("left",",\"depends\":{\"right\":\"*\"}"));
        Files.write(cycle.mods().resolve("right.jar"),jar("right",",\"depends\":{\"left\":\"*\",\"mousetweaks\":\"*\"}"));
        try(var t=new Tests(cycle.mods().getParent())){
            t.offer("consumer",jar("consumer",",\"depends\":{\"left\":\"*\"}"));
            t.prepare();
            check(t.files.isEmpty()&&t.failed.get("consumer").contains("unsafe provider"),"policy reaches fixed point on cycle");
        }
    }
    static void redirects()throws Exception{
        String github=RELEASES.get("autotext")+"1.21.11.jar";
        String asset="https://release-assets.githubusercontent.com/asset?sig=fixture";
        List<String> opened=new ArrayList<>();
        class Fake implements Transport{
            boolean again;
            public java.net.HttpURLConnection connect(java.net.URI uri)throws IOException{
                opened.add(uri.toString());
                return new java.net.HttpURLConnection(uri.toURL()){
                    {setInstanceFollowRedirects(true);}
                    public void connect(){}
                    public boolean usingProxy(){return false;}
                    public void disconnect(){}
                    public int getResponseCode(){
                        if(getInstanceFollowRedirects())throw new AssertionError("Automatic redirect enabled");
                        return uri.toString().equals(asset)&&!again?200:302;
                    }
                    public String getHeaderField(String name){return uri.toString().equals(github)?asset:artifact(MOUSE,"v");}
                    public InputStream getInputStream(){
                        if(getResponseCode()!=200)throw new AssertionError("Read redirect body");
                        return new ByteArrayInputStream(new byte[]{1});
                    }
                };
            }
        }
        var fake=new Fake();
        check(fetch(github,2,fake).length==1&&opened.equals(List.of(github,asset)),"single validated redirect");
        fake.again=true;opened.clear();
        OneClientTests.reject(()->fetch(github,2,fake),"Unexpected redirect");
        check(opened.equals(List.of(github,asset)),"no second hop");
        opened.clear();
        OneClientTests.reject(()->fetch(artifact("safe","v"),2,fake),"Unexpected redirect");
        OneClientTests.reject(()->fetch(artifact(BLOCKS,"v"),2,fake),"Download blocked");
        check(opened.equals(List.of(artifact("safe","v"))),"no blocked CDN connection");
        requireArchiveResponse(0,"200");
        OneClientTests.reject(()->requireArchiveResponse(0,"302"),"Unexpected redirect");
        OneClientTests.reject(()->requireArchiveResponse(0,"206"),"download failed");
        OneClientTests.reject(()->requireArchiveResponse(18,"200"),"download failed");
        OneClientTests.reject(()->requireArchiveResponse(0,""),"download failed");
        OneClientTests.reject(()->fetch(artifact(BLOCKS,"v"),2),"Download blocked");
    }
    static void resolutionPolicy(Path base)throws Exception{
        var target=UpdateTests.target(base.resolve("real-resolution"));
        try(var feed=new UpdateTests.Feed(target,new ArrayList<>());
            var t=new Tests(target.mods().getParent()){
                final List<String> requests=new ArrayList<>();
                @Override String read(String url){
                    if(!cache.containsKey(url))throw new AssertionError("Unexpected metadata "+url);
                    return cache.get(url);
                }
                @Override byte[] download(FileSpec f){requests.add(f.version());return feed.payload.get(f.url());}
            }){
            for(Json row:inventory())t.cache.put(MR+"project/"+id(row)+"/version","[]");
            t.cache.put(MR+"version/embed","{\"id\":\"embed\",\"project_id\":\"aC3cM3Vq\"}");
            String project="AtOSAunf";
            byte[] payload=jar("obe","");
            String direct=feed.release(project,"direct","2025-04-01","1.20","fabric",jar("obe","",jar("bbe","")),
                "[{\"dependency_type\":\"embedded\",\"project_id\":\"ONZm0H7Y\"}]");
            String pinned=feed.release(project,"pinned","2025-03-01","1.20","fabric",jar("obe","",jar("mousetweaks","")),
                "[{\"dependency_type\":\"embedded\",\"version_id\":\"embed\"}]");
            String required=feed.release(project,"requires","2025-02-01","1.20","fabric",versionedJar("obe","2.0",""),
                "[{\"dependency_type\":\"required\",\"project_id\":\"aC3cM3Vq\"}]");
            String safe=feed.release(project,"safe","2025-01-01","1.20","fabric",payload,"[]");
            t.cache.put(MR+"project/"+project+"/version","["+String.join(",",direct,pinned,required,safe)+"]");
            for(String version:List.of("direct","pinned","requires"))
                OneClientTests.reject(()->t.resolve(project,version),"dependency blocked");
            t.cache.put(MR+"version/mismatch","{\"id\":\"mismatch\",\"project_id\":\"ONZm0H7Y\"}");
            OneClientTests.reject(()->t.dependencies(Json.parse(
                "{\"dependencies\":[{\"dependency_type\":\"embedded\",\"project_id\":\"safe\",\"version_id\":\"mismatch\"}]}")),
                "Embedded project mismatch");
            for(Json row:selection(List.of("All")))t.add(id(row),"");
            t.prepare();
            check(t.requests.equals(List.of("safe"))&&t.files.get(project).version().equals("safe")&&
                t.failed.get(MOUSE).contains("Download blocked")&&t.failed.get(BLOCKS).contains("Download blocked"),
                "real resolution permits only safe older payload across All");
            t.addDependency(new Need(project,"safe"));
            check(!t.alternative(t.files.get(project),"fixture")&&!t.unsuitable.containsKey(project),
                "explicit pin prevents manifest fallback");
        }
    }
    static void fixture(Path base,String name,byte[] old,byte[] other,byte[] candidate,boolean pass)throws Exception{
        Path dir=Files.createDirectory(base.resolve(name));
        Path mods=Files.createDirectory(dir.resolve("mods"));
        if(old!=null)Files.write(mods.resolve("old.jar"),old);
        try(Tests t=new Tests(dir)){
            if(other!=null)t.offer("other",other);
            t.offer("candidate",candidate);t.prepare();t.install();
            check(Files.exists(mods.resolve("candidate.jar"))==pass,name+" "+t.failed);
            if(old!=null)check(Arrays.equals(old,Files.readAllBytes(mods.resolve("old.jar"))),name+" preserved");
        }
    }
    static byte[] nbt(int v)throws Exception{
        var b=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(b)){
            out.writeByte(10);out.writeUTF("");out.writeByte(3);out.writeUTF("DataVersion");out.writeInt(v);out.writeByte(0);
        }
        return b.toByteArray();
    }
    static void repairRegressions(Path base)throws Exception{
        var owner=new UpdateOwnership("",false,Map.of(),Map.of(),Map.of(),List.of());
        var ambiguous=UpdateTests.target(base.resolve("possible-owners"));
        byte[] prior=jar("preserved",""),old=jar("app","");
        Files.write(ambiguous.mods().resolve("personal-name.jar"),prior);
        Files.write(ambiguous.mods().resolve("current.jar"),old);
        try(var pages=new UpdateTests.Pages(ambiguous);var t=new SelectionPreview(ambiguous,pages)){
            for(String id:List.of("OWNER001","OWNER002"))
                pages.page(id,pages.row(id,"held",prior,"[]"));
            String conflict=requires("OWNER001","").replace("required","incompatible");
            pages.page("CURRENT1",pages.row("CURRENT1","old",old,"[]"),
                pages.row("CURRENT1","new",versionedJar("app","2",""),conflict));
            pages.page("ADDON001",pages.row("ADDON001","addon",jar("addon",""),conflict));
            pages.page("BRIDGE01",pages.row("BRIDGE01","use",jar("use",",\"depends\":{\"preserved\":\"*\"}"),"[]"));
            t.add("ADDON001","");t.add("BRIDGE01","");
            t.prepare();
            check(t.files.isEmpty()&&t.failed.get("ADDON001").contains("Incompatible with preserved")&&
                t.failed.get("BRIDGE01").contains("unsafe provider")&&
                !pages.requested.contains(artifact("ADDON001","addon")),"owners block conflicts without providing "+t.failed);
            pages.prepare(owner);
            check(pages.changes.isEmpty()&&pages.messages.stream().anyMatch(m->m.contains("Incompatible with installed")),
                "update honors ambiguous owner "+pages.messages);
            String privateHash=digest(prior,128);
            check(java.util.stream.Stream.concat(pages.reads.stream(),pages.requested.stream())
                .noneMatch(u->u.contains(privateHash)||u.contains("personal-name")||u.contains(ambiguous.root().toString())),
                "local evidence stays private");
        }
        var late=UpdateTests.target(base.resolve("late-source"));
        Files.write(late.mods().resolve("unmatched.jar"),prior);
        try(var pages=new UpdateTests.Pages(late);var t=new SelectionPreview(late,pages)){
            pages.page("ALIB0001",pages.row("ALIB0001","new",jar("library",""),"[]"));
            pages.page("ZAPP0001",pages.row("ZAPP0001","bad",jar("app","",jar("bbe","")),"[]"),
                pages.row("ZAPP0001","good",jar("app",""),requires("LATE0001","")));
            // This project is discoverable only when the inspected candidate falls back.
            pages.page("LATE0001",pages.row("LATE0001","old",prior,requires("ALIB0001","old")),
                pages.row("LATE0001","new",jar("late",""),"[]"));
            pages.catalog.removeLast();
            t.add("ALIB0001","");t.add("ZAPP0001","");
            t.prepare();
            check(pages.requested.contains(artifact("ALIB0001","new"))&&pages.requested.contains(artifact("ZAPP0001","bad"))&&
                pages.reads.contains(MR+"project/LATE0001/version")&&!t.files.containsKey("ALIB0001")&&
                t.failed.get("ALIB0001").contains("pinned by")&&!t.inspected.containsKey("ALIB0001"),
                "late reverse pin invalidates a staged selection "+t.failed);
        }
        for(String mode:List.of("missing","empty","hash","mismatch","wrong-level","valid")){
            var target=UpdateTests.target(base.resolve("artifact-"+mode));
            try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
                byte[] inner=jar("inside","");
                String proof=pages.row("INSIDE01","child",inner,"[]");
                if(mode.equals("missing"))proof=proof.replace("\"files\"","\"absent\"");
                if(mode.equals("empty"))proof=proof.substring(0,proof.indexOf("\"files\""))+"\"files\":[]}";
                if(mode.equals("hash"))proof=proof.replace(digest(inner,128),"short");
                pages.cache.put(MR+"version/child",proof);
                byte[] nested=switch(mode){
                    case "mismatch" -> jar("different","");
                    case "wrong-level" -> jar("middle","",inner);
                    default -> inner;
                };
                pages.page("PARENT01",pages.row("PARENT01","pack",jar("parent","",nested),embedded("child")));
                t.add("PARENT01","");t.prepare();
                check(t.files.containsKey("PARENT01")==mode.equals("valid")&&
                    pages.requested.size()==(Set.of("valid","mismatch","wrong-level").contains(mode)?1:0),
                    "embedded release proof "+mode+" "+t.failed);
            }
        }
        for(boolean reverse:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("stable-order-"+reverse));
            try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
                String a=pages.row("SORT0001","a",jar("alpha",""),"[]");
                String b=pages.row("SORT0001","b",jar("beta",""),"[]");
                pages.page("SORT0001",reverse?b:a,reverse?a:b);
                String bad=pages.row("MULTI001","multi",jar("multi",""),"[]");
                int start=bad.indexOf("[{",bad.indexOf("\"files\""))+1,end=bad.lastIndexOf(']');
                String primary=bad.substring(start,end);
                pages.page("MULTI001",bad.substring(0,end)+","+primary.replace("multi.jar","second.jar")+bad.substring(end));
                t.add("SORT0001","");t.add("MULTI001","");t.prepare();
                check(t.files.keySet().equals(Set.of("SORT0001"))&&pages.requested.equals(List.of(artifact("SORT0001","a"))),
                    "stable tie and ambiguous primary "+t.failed);
            }
        }
        for(boolean offline:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("empty-digest-"+offline));
            try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
                pages.page(MOUSE,pages.row(MOUSE,"original",prior,"[]"));
                pages.page(BLOCKS,pages.row(BLOCKS,"block",jar("bbe",""),"[]"));
                pages.page("COPY0001",pages.row("COPY0001","copy",prior,"[]"));
                if(offline)pages.cache.remove(MR+"project/"+BLOCKS+"/version");
                t.add("COPY0001","");
                if(offline)OneClientTests.reject(t::prepare,"Incomplete public discovery");
                else t.prepare();
                check(t.files.isEmpty()&&pages.requested.isEmpty()&&pages.reads.contains(MR+"project/"+MOUSE+"/version"),
                    "fresh install checks denied digests before transfer");
            }
        }
        for(boolean fabric:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("preflight-cycle-"+fabric));
            try(var pages=new UpdateTests.Pages(target);var t=new SelectionPreview(target,pages)){
                pages.page("AOK00001",pages.row("AOK00001","safe",jar("safe",""),"[]"));
                pages.page("LEFT0001",pages.row("LEFT0001","left",jar("left",fabric?",\"depends\":{\"right\":\"*\"}":""),
                    fabric?"[]":requires("RIGHT001","")));
                pages.page("RIGHT001",pages.row("RIGHT001","right",jar("right",fabric?",\"depends\":{\"left\":\"*\"}":""),
                    fabric?"[]":requires("LEFT0001","")));
                t.add("AOK00001","");t.add("LEFT0001","");t.add("RIGHT001","");
                OneClientTests.reject(t::prepare,"Dependency cycle");
                OneClientTests.reject(t::install,"Missing or changed preview");
                check(t.files.isEmpty()&&Files.notExists(target.mods().resolve("safe.jar")),"cycle before unrelated publication");
            }
        }
        managedOrdering(base);
    }
    static void managedOrdering(Path base)throws Exception{
        for(String mode:List.of("ok","cycle","late-pin","first-failure","partial","before","after")){
            Path data=Files.createDirectories(base.resolve("managed-order-"+mode)).toRealPath();
            Path root=Files.createDirectories(data.resolve("clusters/example"));
            Path mods=Files.createDirectory(root.resolve("mods"));
            Target target=new Target(root,"Synthetic","1.20","fabric","0.16.14","17",mods,root,data,"8","","");
            byte[] held=jar("bridge",""),leaf=jar("leaf",""),app=jar("app","");
            Path folder=data.resolve("metadata/packages/mods/modrinth/BRIDGE01");
            Path original=Files.write(Files.createDirectories(folder.resolve("held")).resolve("held.jar"),held);
            Path alternate=Files.write(Files.createDirectories(folder.resolve("other")).resolve("held.jar"),held);
            Path link=Files.createSymbolicLink(mods.resolve("held.jar"),original);
            String sha=UpdateFiles.hash(original,"SHA-1");
            String manifest="""
                {"version":1,"cluster_id":8,"entries":[{"path":"mods/held.jar","hash":"%s"}]}
                """.formatted(sha);
            Path record=Files.writeString(root.resolve(".oneclient-mods.json"),manifest);
            List<String> attempts=new ArrayList<>();
            try(var pages=new UpdateTests.Pages(target);var t=new Installer(target,"1.20","fabric",m->{}){
                @Override void checkLauncher(){} // No launcher or process queries in synthetic tests.
                @Override List<Json> discoveryCatalog(){return pages.catalog;}
                @Override String read(String url)throws IOException{return pages.read(url);}
                @Override byte[] transfer(String url)throws IOException{return pages.download(url);}
                void retarget()throws IOException{
                    Files.delete(link);
                    Files.createSymbolicLink(link,alternate);
                }
                @Override void beforePublication(String name)throws IOException{
                    attempts.add(name);
                    if(mode.equals("before"))retarget();
                    if(mode.equals("first-failure")||mode.equals("partial")&&name.equals("app.jar"))
                        throw new IOException("synthetic stop");
                }
                @Override void afterPublication(String name)throws IOException{
                    if(mode.equals("after"))retarget();
                }
            }){
                t.loaderVersion="0.16.14";t.javaVersion="17";
                if(mode.equals("late-pin")){
                    pages.page("BRIDGE01",pages.row("BRIDGE01","held",held,"[]"),
                        pages.row("BRIDGE01","two",versionedJar("bridge","2",""),"[]"));
                    pages.page("ZAPP0001",pages.row("ZAPP0001","bad",jar("app","",jar("bbe","")),"[]"),
                        pages.row("ZAPP0001","good",app,requires("BRIDGE01","two")));
                    t.add("BRIDGE01","");t.add("ZAPP0001","");t.prepare();
                    check(t.files.isEmpty()&&t.reused.isEmpty()&&t.inspected.isEmpty()&&t.names.contains("held.jar")&&
                        pages.requested.equals(List.of(artifact("ZAPP0001","bad")))&&t.failed.get("BRIDGE01").contains("Preserving existing project"),
                        "managed late exact selection cannot reuse held bytes "+t.failed);
                }else{
                    pages.page("AAPP0001",pages.row("AAPP0001","app",app,requires("BRIDGE01","held")));
                    pages.page("BRIDGE01",pages.row("BRIDGE01","held",held,requires("CLEAF001","")));
                    pages.page("CLEAF001",pages.row("CLEAF001","leaf",leaf,mode.equals("cycle")?requires("AAPP0001",""):"[]"));
                    t.add("AAPP0001","");
                    if(mode.equals("cycle")){
                        OneClientTests.reject(t::prepare,"Dependency cycle");
                        check(attempts.isEmpty()&&t.files.isEmpty(),"reused cycle rejected before first write");
                    }else{
                        t.prepare();
                        check(t.reused.equals(Set.of("BRIDGE01"))&&t.files.size()==3&&
                            !pages.requested.contains(artifact("BRIDGE01","held")),"real managed reuse "+t.failed);
                        if(mode.equals("ok"))t.install();
                        else OneClientTests.reject(t::install,switch(mode){
                            case "partial" -> "Verified writes [leaf.jar]";
                            case "before","after" -> "Target changed";
                            default -> "synthetic stop";
                        });
                        OneClientTests.reject(t::install,"already consumed");
                        boolean wroteLeaf=Set.of("ok","partial","after").contains(mode);
                        check(attempts.equals(Set.of("ok","partial").contains(mode)?List.of("leaf.jar","app.jar"):List.of("leaf.jar"))
                            &&Files.exists(mods.resolve("leaf.jar"))==wroteLeaf&&Files.exists(mods.resolve("app.jar"))==mode.equals("ok"),
                            "dependency-first published prefix "+mode+" "+attempts);
                        if(wroteLeaf)check(Arrays.equals(leaf,Files.readAllBytes(mods.resolve("leaf.jar"))),"verified prefix");
                    }
                }
                check(Files.readSymbolicLink(link).equals(Set.of("before","after").contains(mode)?alternate:original)&&
                    Arrays.equals(held,Files.readAllBytes(original))&&Arrays.equals(held,Files.readAllBytes(alternate))&&
                    Files.readString(record).equals(manifest),"managed files preserved "+mode);
                String hash=digest(held,128);
                check(java.util.stream.Stream.concat(pages.reads.stream(),pages.requested.stream())
                    .noneMatch(u->u.contains(sha)||u.contains(hash)||u.contains(data.toString())||u.contains("held.jar")),
                    "no installed fingerprint or private path in calls");
            }
        }
    }
    static void range(String rule,String pos,String neg){
        check(accepts(new Json(rule),pos),rule+" "+pos);
        check(!accepts(new Json(rule),neg),rule+" "+neg);
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory("modorbit-test-").toRealPath();
        try{
            range("^0.2.3","0.3.0","1.0.0");
            range("^0.0.3","0.0.4","0.0.2");
            range("~1.18","1.18.2","1.19");
            range("1.20.x","1.20.4","1.21.0");
            range("1.*","1.18.2","2.0");
            range(">=1.0.0-beta.2","1.0.0-beta.10","1.0.0-alpha");
            range(">=1.20- <1.20.1-","1.20-alpha.1","1.20.1-beta");
            range(">=1.20","1.20+build","1.20-rc.1");
            check(accepts(Json.parse("[\"1.19\",\"1.20\"]"),"1.20"),"OR");
            check(!accepts(new Json("???"),"1.20"),"unknown range");
            Files.createDirectories(base.resolve("unsupported/mods"));
            for(String loader:List.of("vanilla","other","unknown"))
                blocked(()->new Installer(base.resolve("unsupported"),"1.20",loader,s->{}),"unsupported "+loader);
            var old=jar("lib","");
            var bad=jar("app",",\"depends\":{\"lib\":\">=2\"}");
            var ok=jar("app",",\"depends\":{\"lib\":\">=1\"}");
            Files.createDirectories(base.resolve("fallback/mods"));
            try(var t=new Tests(base.resolve("fallback")){
                FileSpec candidate(String id,String pin,boolean checkPins)throws IOException{
                    try{
                        payload.put(id,ok);
                        return new FileSpec(id,"older","older.jar",artifact(id,"older"),digest(ok,128),List.of(),List.of());
                    }catch(Exception e){throw new IOException(e);}
                }
            }){
                t.aliases.put("app","app");t.offer("lib",old);t.offer("app",bad);
                t.prepare();
                check(t.files.keySet().equals(Set.of("lib","app"))&&"older".equals(t.files.get("app").version())
                    &&t.inspected.keySet().equals(t.files.keySet())&&!t.names.contains("app.jar"),
                    "fallback must reach compatible staged release before commit "+t.failed);
                t.install();
                check(!Files.exists(t.mods.resolve("app.jar")),"superseded release published");
                check(Arrays.equals(Files.readAllBytes(t.mods.resolve("older.jar")),ok),"wrong fallback bytes");
                check(Arrays.equals(Files.readAllBytes(t.mods.resolve("lib.jar")),old),"fallback provider missing");
            }
            fixture(base,"existing-old",old,null,bad,false);
            fixture(base,"staged-old",null,old,bad,false);
            fixture(base,"existing-valid",old,null,ok,true);
            fixture(base,"staged-valid",null,old,ok,true);
            fixture(base,"missing",null,null,ok,false);
            fixture(base,"duplicate",old,null,old,false);
            fixture(base,"java",null,null,jar("app",",\"depends\":{\"java\":\">=21\"}"),false);
            fixture(base,"loader",null,null,jar("app",",\"depends\":{\"fabricloader\":\">=0.17\"}"),false);
            var server=jar("lib",",\"environment\":\"server\"");
            fixture(base,"server",null,null,server,false);
            fixture(base,"server-provider",server,null,ok,false);
            for(String type:List.of("breaks","conflicts")){
                byte[] conflict=jar("app",",\""+type+"\":{\"lib\":\"<2\"}");
                fixture(base,type+"-old",old,null,conflict,false);
                fixture(base,type+"-reverse",conflict,null,old,false);
                fixture(base,type+"-staged",null,old,conflict,false);
                fixture(base,type+"-reverse-staged",null,conflict,old,false);
                fixture(base,type+"-unknown",old,null,jar("app",",\""+type+"\":{\"lib\":\"???\"}"),false);
                fixture(base,type+"-nested",old,null,jar("outer","",conflict),false);
                fixture(base,type+"-existing-nested",jar("outer","",conflict),null,old,false);
            }
            fixture(base,"nested-ok",old,null,jar("outer","",jar("middle","",ok)),true);
            fixture(base,"nested-deep",old,null,jar("outer","",jar("middle","",bad)),false);
            fixture(base,"nested-provider",null,null,jar("outer",",\"depends\":{\"lib\":\"1.x\"}",old),true);
            fixture(base,"nested-server",null,null,jar("outer",",\"depends\":{\"lib\":\"*\"}",server),false);
            fixture(base,"nested-corrupt",null,null,jar("outer","",new byte[]{1}),false);
            Path temp=Files.createDirectory(base.resolve("disabled")),mods=Files.createDirectory(temp.resolve("mods"));
            Path disabled=Files.write(mods.resolve("some-lib.jar.disabled"),jar("some-lib",""));
            byte[] before=Files.readAllBytes(disabled);
            try(var t=new Tests(temp)){
                t.offer("app",jar("app",",\"depends\":{\"some-lib\":\"*\"}"));t.prepare();
                check(t.files.isEmpty(),"disabled provider");
            }
            try(var t=new Tests(temp)){
                t.offer("some-lib",before);t.prepare();t.install();
                check(Arrays.equals(Files.readAllBytes(disabled),before)&&Files.exists(mods.resolve("some-lib.jar")),"separate active");
                blocked(t::install,"target drift");
            }
            try(var t=new Tests(temp)){
                t.offer("some-lib",jar("other",""));
                t.offer("bad",old);t.payload.put("bad",bad);
                t.offer("wrong",ok,new Need("bad",""));
                t.offer("missing",old,new Need("none",""));
                t.prepare();
                check(t.files.isEmpty()&&t.failed.size()==4,"collision hash dependencies "+t.failed);
            }
            try(var t=new Tests(temp)){
                t.installedFixture("some-lib","r1",before);
                t.offer("some-lib",before);t.offer("addon",jar("addon",""),new Need("some-lib","r1"));
                t.prepare();t.install();
                check(t.reused.contains("some-lib")&&Files.exists(mods.resolve("addon.jar")),"reuse verified active requirement");
            }
            blocked(()->publish(disabled,bad),"atomic collision");
            check(Arrays.equals(before,Files.readAllBytes(disabled)),"collision unchanged");
            Path src=Files.write(base.resolve("sample.nbt"),nbt(4671));
            blocked(()->hotbar(src,temp,"1.20"),"older game");
            blocked(()->Hotbar.verify(nbt(42),"1.21.11"),"wrong data version");
            hotbar(src,temp,"1.21.11");
            Path dest=temp.resolve("hotbar.nbt");
            check(Files.mismatch(src,dest)==-1,"import");
            Files.write(dest,nbt(123));
            hotbar(src,temp,"1.21.11");
            check(Arrays.equals(nbt(123),Files.readAllBytes(dest)),"preserved hotbar");
            try(var paths=Files.list(temp)){check(paths.filter(p->p.getFileName().toString().startsWith("hotbar-")).count()==2,"candidate and backup");}
            {
                var t=new Resolver("1.20","fabric");
                String data="{\"id\":\"ABC12345\",\"slug\":\"demo\"}";
                for(String key:List.of("ABC12345","demo"))t.cache.put(MR+"project/"+key,data);
                t.cache.put(MR+"project/ABC12345/version","[{\"id\":\"release\",\"project_id\":\"ABC12345\",\"game_versions\":[\"1.20\"],\"loaders\":[\"fabric\"],\"dependencies\":[],\"files\":[{\"filename\":\"a.jar\",\"url\":\""+artifact("ABC12345","release")+"\",\"hashes\":{\"sha512\":\""+"a".repeat(128)+"\"}}]}]");
                check(t.resolve("demo","").equals(t.resolve("ABC12345","")),"slug and canonical");
                blocked(()->t.resolve("demo","wrong"),"wrong pin");
                t.add("ABC12345","wrong");
                t.add("ABC12345","");
                t.settleSelections();
                check(t.files.isEmpty()&&t.failed.containsKey("ABC12345"),"explicit unavailable pin cannot be relaxed");
                String baseRelease=t.cache.get(MR+"project/ABC12345/version");
                String parent=baseRelease.substring(1,baseRelease.length()-1).replace("ABC12345","PARENT01")
                    .replace("\"dependencies\":[],\"files\"", "\"dependencies\":[{\"dependency_type\":\"required\",\"project_id\":\"ABC12345\",\"version_id\":\"wrong\"}],\"files\"");
                t.cache.put(MR+"project/PARENT01",data.replace("ABC12345","PARENT01"));
                t.cache.put(MR+"project/PARENT01/version","["+parent+"]");
                blocked(()->t.resolve("PARENT01",""),"never substitute a pin");
                t.cache.put(MR+"project/PARENT01/version","["+parent+","+parent.replace("release","older").replace("wrong","release")+"]");
                check(t.resolve("PARENT01","").version().equals("older"),"exact compatible parent fallback");
                for(String[] pair:new String[][]{{"1.20.1","fabric"},{"1.20","forge"}}){
                    var r=new Resolver(pair[0],pair[1]);r.cache=t.cache;
                    blocked(()->r.resolve("demo",""),"wrong loader or game");
                }
            }
            var ids=inventory().stream().map(Resolver::id).toList();
            check(new HashSet<>(ids).size()==166&&!ids.contains("xAGJ6rQS")&&ids.containsAll(List.of("OhduvhIc","rIC2XJV4","bEpr0Arc",
                "AANobbMI","P7dR8mSH","EsAfCjCV","autotext","bettercloaks")),"both package folders");
            var releaseResolver=new Resolver("26.4.1","fabric");
            for(String id:RELEASES.keySet()){
                var spec=releaseResolver.resolve(id,"");
                check(spec.url().startsWith(RELEASES.get(id))&&spec.hash().length()==128,"verified GitHub release");
                check(new Resolver("1.21.11","fabric").resolve(id,"").name().endsWith("+1.21.11.jar"),"1.21.11 release");
                blocked(()->new Resolver("1.20.1","fabric").resolve(id,""),"other game");
            }
            var item=inventory().stream().filter(e->!e.str("bundleVersion").isBlank()).findFirst().orElseThrow();
            check(releaseResolver.bundled(item,item.str("bundleVersion"),item.str("sha512"))
                &&!releaseResolver.bundled(item,item.str("bundleVersion"),"bad")
                &&!new Resolver("26.4.2","fabric").bundled(item,item.str("bundleVersion"),item.str("sha512")),"exact bundle only");
            check(catalogEntries().size()==168&&inventory().size()==166&&inventory().stream().allMatch(m->CATEGORIES.contains(m.str("category"))&&!m.str("filename").endsWith(".disabled")),"inventory");
            check(Json.parse("\uFEFF{\"id\":\"sample\"}").str("id").equals("sample"),"UTF-8 BOM");
            check(OneClient.usesClusterMods("0.15.0")&&!OneClient.usesClusterMods("0.9.0"),"OneClient mods layout");
            check(Target.isSupportedGame("26.4.1")&&!Target.isSupportedGame("1.8.9"),"supported releases");
            Path prism=Files.createDirectory(base.resolve("synthetic-prism"));
            Files.createDirectories(prism.resolve("minecraft/mods"));
            Files.writeString(prism.resolve("mmc-pack.json"),"""
                {"components":[{"uid":"net.minecraft","version":"1.20"},
                  {"uid":"net.fabricmc.fabric-loader","version":"0.16.14"}]}
                """);
            Files.writeString(prism.resolve("instance.cfg"),"JavaVersion=17.0.10");
            Target target=Target.open(prism);
            check(target.game().equals("1.20")&&target.loader().equals("fabric")&&target.javaVersion().equals("17.0.10"),"Prism");
            Path home=base.toRealPath();
            check(OneClient.config("Mac OS X",home,"ignore").equals(home.resolve("Library/Application Support/Polyfrost/OneClient")),"macOS OneClient");
            check(OneClient.config("Windows 11",home,home.resolve("roaming").toString()).equals(home.resolve("roaming/Polyfrost/OneClient")),"Windows APPDATA");
            check(OneClient.config("Windows 10",home,null).equals(home.resolve("AppData/Roaming/Polyfrost/OneClient")),"Windows fallback");
            for(String sep:List.of("\n","\r\n")){
                Path folder=Files.createTempDirectory(home,"options");
                Path options=folder.resolve("options.txt");
                String content=String.join(sep,"version:5141","maxFps:100","key_jump:key.keyboard.space","soundDevice:Default","preferDXGIPresent:false","macFullscreenMenuVisibility:true","custom:a:b","");
                Files.writeString(options,content);
                check(GameOptions.destination(Target.open(folder)).equals(options),"standalone options");
                var editor=GameOptions.open(options);
                var imported=editor.merge("version:5141\nmaxFps:144\npreferDXGIPresent:true\nmacFullscreenMenuVisibility:false\nsoundDevice:Other\nmissing:1",true);
                check(imported.contents().equals(content.replace("maxFps:100","maxFps:144")),"preserve device, version and newline");
                var manual=editor.merge(imported.contents().replace("custom:a:b","custom:a:c"),false);
                blocked(()->editor.merge("oops",false),"invalid format");
                blocked(()->editor.merge(content.replace("5141","1"),false),"version protected");
                Path backup=editor.save(manual,()->{});
                check(Files.readString(backup).equals(content)&&Files.readString(options).equals(manual.contents()),"save and backup");
                blocked(()->editor.save(imported,()->{}),"stale options");
            }
            repairRegressions(base);
            blockedDownloads(base);
            OneClientTests.run(home);
            UpdateTests.run(base);
            System.out.println("PASS "+checks+" checks");
        }finally{
            try(var paths=Files.walk(base)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
}
