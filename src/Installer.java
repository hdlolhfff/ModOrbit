import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

class Installer extends Resolver implements AutoCloseable {
    private static final int MAX_ARCHIVES=256;
    private static final long NESTED_LIMIT = 256L * 1024 * 1024;
    record Conflict(String id,Json rule){}
    record Mod(Set<String> ids,Json meta,List<Json> closure,Set<String> contentProjects,List<Embedded> nested,
               Map<Json,FabricModule> moduleHashes,Map<String,Set<String>> offers,List<Conflict> conflicts){
        Mod(Set<String> ids,Json meta,List<Json> closure,Set<String> contentProjects,List<Embedded> nested,
            Map<Json,FabricModule> moduleHashes){
            this(ids,meta,List.copyOf(closure),contentProjects,nested,moduleHashes,offerIndex(closure),conflictRules(closure));
        }
        // Index only static manifest facts. Evaluate each rule against the
        // providers and exclusions in the current plan, including nested JARs.
        private static Map<String,Set<String>> offerIndex(List<Json> closure){
            var map=new HashMap<String,Set<String>>();
            for(Json meta:closure)for(String id:identities(meta))
                map.computeIfAbsent(id,k->new HashSet<>()).add(meta.str("version"));
            map.replaceAll((k,v)->Set.copyOf(v));
            return Map.copyOf(map);
        }
        private static List<Conflict> conflictRules(List<Json> closure){
            var rules=new ArrayList<Conflict>();
            for(Json meta:closure)for(String field:List.of("breaks","conflicts"))
                for(String id:meta.get(field).keys())rules.add(new Conflict(id,meta.get(field).get(id)));
            return List.copyOf(rules);
        }
    }
    @Override void skippedRelease(String project,String version,String reason){
        log.accept("SKIP release "+project+" "+version+"  "+reason);
    }
    final Path root,mods;
    private final PinnedDirectory directory;
    private final Map<String,FileSpec> inspectedRelease=new HashMap<>();
    private final Map<String,byte[]> staged=new HashMap<>();
    record Observed(PinnedDirectory.Stamp entry,Path destination,PinnedDirectory.Stamp provider,String hash){}
    private final Map<String,Observed> installed=new LinkedHashMap<>();
    private boolean attempted;
    // Test seams run inside the checks and cannot bypass them.
    void openedPackage()throws IOException{}
    void beforePublication(String name)throws IOException{}
    void atExclusiveWrite(String name)throws IOException{}
    void afterPublication(String name)throws IOException{}
    final Consumer<String> log;
    Map<String,Mod> inspected=new LinkedHashMap<>();
    Map<String,Mod> existing=new LinkedHashMap<>();
    private final Map<String,Set<String>> existingProjects=new HashMap<>();
    // A preference only. All claims, including ambiguous ones, are still checked.
    private final Map<String,String> installedByProject=new HashMap<>();
    private final Map<String,Set<String>> scannedIds=new HashMap<>();
    private long identifiedAt=-1;
    private record InstallPlan(List<List<FileSpec>> batches,int total){}
    private InstallPlan approvedOrder;
    static final int INSTALL_WIDTH=PreviewWork.ARCHIVES;
    private final Map<String,Json> upstream=new HashMap<>();
    private final Map<String,Provider> preserved=new HashMap<>();
    Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Target target;
    private UpdateOwnership ownership;
    private final Map<String,String> sha1=new HashMap<>();
    String observedSha1(String name){return sha1.get(name);}
    void bindOwnership(UpdateOwnership owner)throws IOException{
        if(identifiedAt>=0||ownership!=null)throw skip("Create a fresh ownership preview");
        for(String name:sha1.keySet())owner.checkObserved(name,sha1.get(name));
        ownership=owner;
    }
    private final Map<String,String> verifiedHashes=new HashMap<>();
    private final Map<String,Observed> snapshot;
    Installer(Target target,String game,String loader,Consumer<String> log)throws IOException{
        this(target.mods().getParent(),game,loader,log,target);
    }
    Installer(Path root,String game,String loader,Consumer<String> log)throws IOException{
        this(root,game,loader,log,null);
    }
    private Installer(Path root,String game,String loader,Consumer<String> log,Target target)throws IOException{
        super(game,loader);
        this.target=target;
        if(!Target.supportedLoader(loader)||target!=null&&!target.loader().isEmpty()&&!loader.equals(target.loader()))
            throw skip("Unsupported or mismatched loader");
        this.root=root.toAbsolutePath();
        mods=this.root.resolve("mods");
        if(target!=null&&!mods.equals(target.mods()))throw skip("Target path changed");
        this.log=log;
        directory=new PinnedDirectory(mods);
        try{snapshot=scan(true);}
        catch(IOException|RuntimeException|Error ex){directory.close();throw ex;}
    }

    private Map<String,Observed> scan(boolean inspect)throws IOException{
        var before=directory.current();
        Map<String,Observed> state=new TreeMap<>();
        ManagedJars managed=target!=null&&target.oneClientData()!=null&&
            (!target.nonFabric()||!Files.notExists(target.root().resolve(".oneclient-mods.json"),NOFOLLOW_LINKS))?
            ManagedJars.open(target,mods):null;
        var observed=new HashSet<String>();
        Map<Path,PinnedDirectory.Stamp> destinations=new HashMap<>();
        for(String n:directory.names()){
            if(inspect)PreviewWork.checkpoint();
            var attr=directory.find(n);
            if(attr==null)throw skip("Entry disappeared: "+n);
            if(inspect&&!names.add(n))throw skip("Ambiguous filename: "+n);
            Path destination=null;
            PinnedDirectory.Stamp provider=null;
            String sha="",manifestHash=null;
            byte[] bytes=null;
            if(attr.link()){
                if(managed==null)throw skip("Linked mod outside a registered OneClient cluster");
                var jar=managed.verify(directory,n,attr,this::openedPackage);
                destinations.put(jar.destination(),jar.file());
                destination=jar.destination();
                provider=jar.file();
                bytes=jar.bytes();manifestHash=jar.sha1();
            }else if(n.toLowerCase(Locale.ROOT).endsWith(".jar")){
                bytes=directory.read(n,attr,LIMIT);
                if(managed!=null)manifestHash=managed.checkBytes(n,bytes);
            }else if(inspect&&n.toLowerCase(Locale.ROOT).endsWith(".jar.disabled")){
                log.accept("PRESERVE disabled (inactive)  "+n);
            }
            if(bytes!=null){
                sha=ManagedJars.hash(bytes,"SHA-512");
                observed.add(n);
                if(inspect){
                    verifiedHashes.put(n,sha);
                    sha1.put(n,manifestHash!=null?manifestHash:ManagedJars.hash(bytes,"SHA-1"));
                    try{
                        Mod installed=inspectForLoader(bytes);
                        existing.put(n,installed);
                        var projects=new HashSet<>(installed.contentProjects());
                        if(destination!=null&&destination.startsWith(target.oneClientData().resolve("metadata/packages/mods/modrinth")))
                            projects.add(destination.getParent().getParent().getFileName().toString());
                        scannedIds.put(n,Set.copyOf(projects));
                        existingProjects.put(n,Set.copyOf(projects));
                        String blocked=blockedProject(projects);
                        if(!blocked.isEmpty()){
                            prohibit(sha,blocked);
                            log.accept("PRESERVE  "+n+"  "+blocked+" (download blocked)");
                        }
                    }
                    catch(Exception e){throw skip("Cannot check conflicts in "+n+" — "+
                        Objects.requireNonNullElse(e.getMessage(),e.getClass().getSimpleName()));}
                }
            }
            state.put(n,new Observed(attr,destination,provider,sha));
        }
        // Recheck early entries after reading the rest of a potentially large cluster.
        for(var item:destinations.entrySet()){
            Path path=item.getKey();
            try(var parent=new PinnedDirectory(path.getParent())){
                parent.require(path.getFileName().toString(),item.getValue());
            }
        }
        for(String n:observed)directory.require(n,state.get(n).entry());
        if(managed!=null)state.put("/.oneclient-mods.json",new Observed(
            managed.manifestId(),null,null,managed.recheck(observed)));
        if(!before.equals(directory.current()))throw skip("Mods directory changed during scan");
        return state;
    }
    static String digest(byte[] data,int length)throws Exception{
        String algorithm=switch(length){case 128->"SHA-512";default->throw skip("Unsupported digest");};
        return ManagedJars.hash(data,algorithm);
    }
    byte[] download(FileSpec f)throws IOException{
        // Alias and ownership decisions are complete before worker dispatch.
        requireAllowed(aliases.getOrDefault(f.id(),f.id()));
        checkDigest(f.hash());
        checkArtifact(f.id(),f.version(),f.url());
        return transfer(f.url());
    }
    byte[] transfer(String url)throws IOException{
        return fetch(url,LIMIT);
    }
    static byte[] entry(ZipFile zip,ZipEntry e,int max)throws IOException{
        try(var in=zip.getInputStream(e)){
            return readLimited(in,max,e.getSize());
        }
    }
    private Mod inspectForLoader(byte[] data)throws IOException{
        return loader.equals("fabric")?inspect(data):LoaderManifest.inspect(data,loader);
    }
    private String loaderKey(){
        return switch(loader){case "fabric"->"fabricloader";case "quilt"->"quilt_loader";default->loader;};
    }
    private String fml;
    private Map<String,String> runtime(){
        var versions=new HashMap<>(Map.of("minecraft",game,"java",javaVersion,loaderKey(),loaderVersion));
        if(fml!=null)versions.put("modorbit:fml",fml);
        return versions;
    }
    private Map<String,Set<String>> runtimeOffers(){
        var offers=new HashMap<String,Set<String>>();
        runtime().forEach((key,value)->offers.put(key,Set.of(value)));
        return offers;
    }
    static Mod inspect(Path path)throws IOException{
        try(var dir=new PinnedDirectory(path.getParent())){
            String name=path.getFileName().toString();
            return inspect(dir.read(name,dir.find(name),LIMIT));
        }
    }
    private static final class ArchiveBudget {
        long bytes=NESTED_LIMIT;
        int archives=MAX_ARCHIVES;
        final FabricModule.Budget fingerprints=new FabricModule.Budget();
    }
    static Mod inspect(byte[] bytes)throws IOException{
        List<Json> closure=new ArrayList<>();
        Set<String> content=new HashSet<>();
        var nested=new ArrayList<Embedded>();
        var moduleHashes=new IdentityHashMap<Json,FabricModule>();
        Json meta=manifest(bytes,closure,content,true,0,new ArchiveBudget(),nested,moduleHashes);
        Set<String> ids=identities(meta);
        return new Mod(ids,meta,closure,Set.copyOf(content),List.copyOf(nested),Collections.unmodifiableMap(moduleHashes));
    }
    static Set<String> identities(Json meta){
        Set<String> ids=new HashSet<>();
        ids.add(meta.str("id"));
        for(Json alias:meta.get("provides").list())ids.add(alias.toString());
        return ids;
    }
    static String blockedProject(Set<String> projects){
        for(String id:new TreeSet<>(projects))if(!blockedName(id).isEmpty())return blockedName(id);
        return "";
    }
    static String blockedIdentity(Mod mod){return blockedProject(mod.contentProjects());}
    // Keep the complete set for conflict checks. Only new dependency
    // satisfaction uses the restricted set. Propagate across both namespaces
    // until stable, including cycles and aliases supplied by affected JARs.
    record Provider(Mod mod,Set<String> projects,List<Need> requires,boolean uncertain){}
    // Identify an independent source for libraries bundled in several JARs.
    // Competing aliases and top-level providers stay ambiguous. Equal nested
    // versions need identical bytes or a verified Fabric API payload match.
    private static final class BundledModules {
        record Copy(String container,FabricModule hash,String raw,Versions version,boolean api){}
        private final Map<String,Copy> standalone=new HashMap<>();
        private final Map<String,String> aliases=new HashMap<>();
        private final Map<String,List<Copy>> copies=new HashMap<>();
        private final Set<String> ambiguous=new HashSet<>();
        BundledModules(Map<String,Provider> graph){
            for(var entry:graph.entrySet()){
                Provider provider=entry.getValue();
                Mod mod=provider.mod;
                if(!client(mod.meta))continue;
                var declared=new HashMap<String,FabricModule>();
                boolean api=!provider.uncertain&&provider.projects.equals(Set.of("P7dR8mSH"))&&
                    mod.meta.str("id").equals("fabric-api");
                for(Json m:mod.closure){
                    String id=m.str("id");
                    var hash=mod.moduleHashes.get(m);
                    for(Json alias:m.get("provides").list()){
                        String key=alias.toString();
                        String prior=aliases.putIfAbsent(key,id);
                        if(hash==null||provider.uncertain||prior!=null&&!prior.equals(id))ambiguous.add(key);
                    }
                    // Two submodules of a single library may each package the
                    // exact same JAR. They introduce just one physical provider.
                    if(declared.containsKey(id)){
                        if(hash==null||declared.get(id)==null||!hash.raw().equals(declared.get(id).raw()))
                            ambiguous.add(id);
                        continue;
                    }
                    declared.put(id,hash);
                    if(hash==null&&m!=mod.meta){ambiguous.add(id);continue;}
                    try{
                        Versions v=Versions.parse(m.str("version"));
                        if(v.pre()!=null){
                            for(String token:v.pre().split("[.]"))if(token.matches("[0-9]+"))Integer.parseInt(token);
                        }
                        var copy=new Copy(entry.getKey(),hash,m.str("version"),v,api);
                        if(hash!=null)copies.computeIfAbsent(id,k->new ArrayList<>()).add(copy);
                        else if(provider.uncertain||standalone.putIfAbsent(id,copy)!=null)ambiguous.add(id);
                    }catch(IllegalArgumentException invalid){ambiguous.add(id);}
                }
            }
        }
        String select(String id,Json rule,Set<String> excluded,String requester){
            if(ambiguous.contains(id))return null;
            // An alias can only share a provider when every declaration
            // comes from the same byte-identical nested library.
            String real=aliases.get(id);
            if(real!=null){
                if(copies.containsKey(id)||standalone.containsKey(id)||standalone.containsKey(real)||
                    ambiguous.contains(real)||aliases.containsKey(real))return null;
                var sources=copies.get(real);
                if(sources==null||sources.size()<2)return null;
                for(Copy c:sources)if(excluded.contains(c.container)||
                    !c.hash.raw().equals(sources.getFirst().hash.raw()))return null;
                return select(real,rule,excluded,requester);
            }
            var claims=copies.get(id);
            if(claims==null)return null;
            Copy root=standalone.get(id);
            if(root!=null){
                // The standalone mod is mandatory. Only prefer a unique,
                // strictly newer compatible version over older nested copies.
                if(excluded.contains(root.container)||!accepts(rule,root.raw))return null;
                for(Copy c:claims)if(excluded.contains(c.container)||c.version.compareTo(root.version)>=0)return null;
                return root.container;
            }
            if(claims.size()<2)return null;
            Copy best=null;
            boolean contested=false;
            for(Copy c:claims){
                contested|=excluded.contains(c.container);
                if(best==null||c.version.compareTo(best.version)>0)best=c;
            }
            // Only a verified, usable Fabric API at the highest version may
            // anchor a tie between differently packaged copies.
            Copy api=null;
            for(Copy c:claims)if(c.api&&!excluded.contains(c.container)&&c.version.compareTo(best.version)==0)api=c;
            Copy chosen=null;
            for(Copy c:claims){
                if(c.version.compareTo(best.version)!=0)continue;
                if(!accepts(rule,c.raw))return null;
                if(!c.hash.raw().equals(best.hash.raw())&&
                    (api==null||!id.startsWith("fabric-")||best.hash.content()==null||
                     !best.hash.content().equals(c.hash.content())))return null;
                if(excluded.contains(c.container))continue;
                // Only the verified Fabric API project can independently
                // satisfy a Fabric module also claimed by an excluded JAR.
                if(contested&&(!id.startsWith("fabric-")||!c.api))continue;
                if(chosen!=null&&chosen.container.equals(requester))continue;
                if(chosen==null||c.container.equals(requester)||c.api&&!chosen.api||
                    c.api==chosen.api&&c.container.compareTo(chosen.container)<0)chosen=c;
            }
            if(chosen==null||!accepts(rule,chosen.raw))return null;
            return chosen.container;
        }
    }
    // A compatibility alias is usable only if an independently safe active
    // provider satisfies the actual rule. Do not infer ownership from provides.
    private static boolean unsafeFabric(Map<String,Provider> graph,Set<String> excluded,
                                         Set<String> affected,String id,Json rule,BundledModules modules){
        // A real excluded provider alongside an alias leaves resolution
        // ambiguous. Never let the alias mask that provider.
        if(affected.contains(id))return modules.select(id,rule,excluded,null)==null;
        if(fabricProject(id).isEmpty())return false;
        for(var entry:graph.entrySet())if(!excluded.contains(entry.getKey()))
            for(String version:entry.getValue().mod.offers.getOrDefault(id,Set.of()))
                if(accepts(rule,version))return false;
        return true;
    }
    static Set<String> restricted(Map<String,Provider> graph){
        return restricted(graph,new BundledModules(graph));
    }
    private static Set<String> restricted(Map<String,Provider> graph,BundledModules modules){
        Set<String> excluded=new HashSet<>(),fabric=new HashSet<>(),projects=new HashSet<>(Set.of(MOUSE,BLOCKS,LOADING_SCREEN));
        boolean changed;
        do{
            changed=false;
            for(var entry:graph.entrySet()){
                var p=entry.getValue();
                if(excluded.contains(entry.getKey())||!client(p.mod.meta))continue;
                boolean unsafe=p.uncertain||!Collections.disjoint(p.projects,projects)||!blockedIdentity(p.mod).isEmpty()||
                    p.requires.stream().anyMatch(n->projects.contains(n.id()))||
                    p.mod.closure.stream().anyMatch(meta->meta.get("depends").keys().stream()
                        .anyMatch(id->unsafeFabric(graph,excluded,fabric,id,meta.get("depends").get(id),modules)));
                if(!unsafe)continue;
                excluded.add(entry.getKey());
                projects.addAll(p.projects);
                fabric.addAll(p.mod.offers.keySet());
                changed=true;
            }
        }while(changed);
        return excluded;
    }
    // A different release may drop a dependency. Skip the transfer only when
    // its own declared requirements still name a quarantined installed project.
    private static Map<String,String> unavailableProjects(Map<String,Provider> graph,Set<String> excluded){
        var result=new HashMap<String,String>();
        for(String name:new TreeSet<>(excluded)){
            if(name.startsWith("/"))continue;
            var p=graph.get(name);
            if(p.uncertain||!blockedIdentity(p.mod).isEmpty()||!blockedProject(p.projects).isEmpty())
                for(String project:p.projects)result.putIfAbsent(project,name);
        }
        return result;
    }
    private static String blockedDependency(String key,Map<String,Provider> graph,Set<String> excluded){
        String reason="Required dependency blocked through an unsafe provider";
        Provider item=graph.get(key);
        var required=new TreeSet<String>();
        for(Json meta:item.mod.closure)required.addAll(meta.get("depends").keys());
        for(String name:new TreeSet<>(excluded)){
            if(name.equals(key))continue;
            Provider other=graph.get(name);
            String file=name.startsWith("/")?other.mod.meta.str("id"):name;
            for(Need need:item.requires)if(other.projects.contains(need.id()))
                return reason+" — "+need.id()+" via "+file;
            for(Json meta:other.mod.closure)for(String id:identities(meta))
                if(required.contains(id))return reason+" — "+id+" via "+file;
        }
        return reason+" for "+item.mod.meta.str("id");
    }
    // Fabric-only identities and requirements may first become visible after
    // inspection. Reject the candidate even when a blocked provider is installed.
    static void checkCandidate(Mod mod)throws IOException{
        String blocked=blockedIdentity(mod);
        if(!blocked.isEmpty())throw new PolicyBlocked("Rejected after inspection: "+blocked+" (Fabric identity)");
    }
    private static Json manifest(byte[] bytes,List<Json> closure,Set<String> content,boolean active,int depth,ArchiveBudget budget,List<Embedded> tree,Map<Json,FabricModule> moduleHashes)throws IOException{
        if(depth>8||--budget.archives<0)throw skip("Nested JAR limits exceeded");
        try(var scratch=new PinnedDirectory.Scratch(bytes);var z=new ZipFile(scratch.archive().toFile())){
            var e=z.getEntry("fabric.mod.json");
            if(e==null)throw skip("Unverified nested or top-level JAR without fabric.mod.json");
            Set<String> paths=new HashSet<>();
            for(var entries=z.entries();entries.hasMoreElements();){
                if(!paths.add(entries.nextElement().getName()))throw skip("Duplicate archive entry");
            }
            Json meta=Json.fabricManifest(UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(entry(z,e,2000000))).toString());
            if(!typed(meta,"id")||!typed(meta,"version"))throw skip("Malformed Fabric identity");
            if(meta.keys().contains("provides")){
                if(!(meta.get("provides").value() instanceof List))throw skip("Invalid provides");
                for(Json alias:meta.get("provides").list()){
                    if(!(alias.value() instanceof String))throw skip("Malformed provider");
                    valid(alias.toString());
                }
            }
            valid(meta.str("id"));
            if(meta.str("version").isBlank())throw skip("Missing provider version");
            String project=fabricProject(meta.str("id"));
            if(!project.isEmpty())content.add(project);
            if(meta.str("environment").equals("server"))active=false;
            else if(!client(meta))throw skip("Unknown client environment");
            for(String key:List.of("depends","breaks","conflicts")){
                if(meta.keys().contains(key)&&!(meta.get(key).value() instanceof Map))throw skip("Malformed "+key);
            }
            if(meta.keys().contains("jars")&&!(meta.get("jars").value() instanceof List))throw skip("Invalid jars");
            if(active)closure.add(meta);
            for(Json child:meta.get("jars").list()){
                if(!typed(child,"file"))throw skip("Malformed nested path");
                ZipEntry item=z.getEntry(child.str("file"));
                if(item==null||item.getSize()<0||(budget.bytes-=item.getSize())<0)throw skip("Invalid nested JAR "+child);
                byte[] nested=entry(z,item,(int)item.getSize());
                if(nested.length!=item.getSize())throw skip("Truncated nested JAR");
                var children=new ArrayList<Embedded>();
                Json childMeta=manifest(nested,closure,content,active,depth+1,budget,children,moduleHashes);
                String childHash=moduleHashes.get(childMeta).raw();
                tree.add(new Embedded(childHash,List.copyOf(children)));
            }
            if(depth>0){
                String fingerprint=active&&meta.str("id").startsWith("fabric-")?
                    FabricModule.fingerprint(z,budget.fingerprints,meta):null;
                moduleHashes.put(meta,new FabricModule(ManagedJars.hash(bytes,"SHA-512"),fingerprint));
            }
            return meta;
        }
    }
    // A JarJar library can also be a standalone mod. Do not stage a second
    // provider unless the loader's bundled-module resolver can prove equivalence.
    private boolean collides(Mod a,Mod b){
        return overlap(a,b)||!loader.equals("fabric")&&
            (!Collections.disjoint(a.ids,b.offers.keySet())||!Collections.disjoint(b.ids,a.offers.keySet()));
    }
    static boolean overlap(Mod a,Mod b){return !Collections.disjoint(a.ids,b.ids);}
    String loaderVersion="",javaVersion="";
    static boolean accepts(Json rule,String version){
        try{return Versions.accepts(rule,version);}
        catch(RuntimeException ex){return false;}
    }
    static void provide(Map<String,Set<String>> providers,Mod m){
        m.offers.forEach((id,versions)->providers.computeIfAbsent(id,k->new HashSet<>()).addAll(versions));
    }
    static boolean client(Json meta){
        return meta.get("environment").value()==null||Set.of("*","client").contains(meta.str("environment"));
    }
    static boolean breaks(Mod a,Mod b){
        return !a.conflicts.isEmpty()&&client(a.meta)&&client(b.meta)&&incompatible(a,b.offers);
    }
    static boolean incompatible(Mod a,Map<String,Set<String>> versions){
        for(Conflict conflict:a.conflicts){
            String id=conflict.id;
            if(!versions.containsKey(id))continue;
            Json rule=conflict.rule;
            if(rule.value()==null)return true;
            for(String v:versions.get(id)){
                if(v.isBlank()||rule.toString().isBlank()||rule.list().isEmpty()&&rule.value() instanceof List)return true;
                try{if(Versions.accepts(rule,v))return true;}
                catch(RuntimeException unknown){return true;}
            }
        }
        return false;
    }
    Set<String> reused=new HashSet<>();
    private void identifyExisting()throws IOException{
        var hashes=verifiedHashes.values().stream().distinct().toList();
        var sources=identifiedAt<0?lookup(hashes):localSources(new TreeSet<>(hashes));
        identifiedAt=evidenceGeneration();
        upstream.clear();
        preserved.clear();
        existingProjects.clear();
        installedByProject.clear();
        sources.values().forEach(this::checkInstalledEvidence);
        requireCompleteDiscovery();
        for(var entry:existing.entrySet()){
            String name=entry.getKey(),hash=verifiedHashes.get(name);
            Json record=source(sources,hash);
            upstream.put(name,record);
            var ids=new HashSet<>(scannedIds.get(name));
            ids.addAll(possibleOwners(hash));
            List<Need> requires=List.of();
            boolean uncertain=risk(entry.getValue())||held(record);
            if(uncertain){groupRisk=true;log.accept("PRESERVE  "+name+"  "+HOLD);}
            if(ownership!=null){
                var link=ownership.links().get(name);
                if(link!=null&&link.enabled()){
                    ids.addAll(link.projects());
                    if(link.ambiguous()||link.projects().stream().anyMatch(id->!id.equals(record.str("project_id")))){
                        log.accept("PRESERVE  "+name+"  OneClient ownership is ambiguous or disagrees with release metadata");
                        uncertain=true;
                    }
                }
            }
            try{
                if(record.value()==null)throw skip("No verified upstream version");
                ids.add(record.str("project_id"));
                Dependencies deps=dependencies(record);
                bindPayload(hash,deps.artifacts(),entry.getValue().nested());
                Path destination=snapshot.get(name).destination();
                if(destination!=null&&destination.startsWith(target.oneClientData().resolve("metadata/packages/mods/modrinth"))&&
                   !destination.getParent().getParent().getFileName().toString().equals(record.str("project_id"))){
                    uncertain=true;
                    log.accept("PRESERVE  "+name+"  conflicting package project");
                }
                if(needsFavorita(deps))uncertain=true;
                requires=deps.edges();
                for(Need child:deps.embedded())if(!blockedName(child.id()).isEmpty())ids.add(child.id());
            }catch(IOException ex){
                if(record.value()!=null&&!uncertainReverseRecord(record))
                    throw skip("Cannot bind preserved embedded evidence for "+name+" ("+ex.getMessage()+")");
                uncertain=true;
                log.accept("PRESERVE  "+name+"  unavailable as provider: "+ex.getMessage());
            }
            String blocked=blockedProject(ids);
            if(!blocked.isEmpty())prohibit(hash,blocked);
            existingProjects.put(name,ids);
            if(!uncertain&&record.value()!=null)installedByProject.put(record.str("project_id"),name);
            preserved.put(name,new Provider(entry.getValue(),ids,requires,uncertain));
        }
    }
    private static final class ExistingProject extends PolicyBlocked {
        final String filename;
        ExistingProject(String filename){super("Preserving existing project "+filename);this.filename=filename;}
    }
    private static final class UnverifiedConstraint extends PolicyBlocked {
        UnverifiedConstraint(String file){super("Unverified reverse constraints from "+file);}
    }
    // A replay can change the needs of a project, so rerun candidate checks.
    // An explicit pin always wins over a preference and must match exactly.
    @Override FileSpec resolve(String id,String pin)throws IOException{
        String name=installedByProject.get(aliases.getOrDefault(id,id));
        if(pin.isEmpty()&&name!=null&&identifiedAt==evidenceGeneration()){
            Json origin=upstream.get(name);
            try{
                FileSpec exact=candidate(origin.str("project_id"),origin.str("id"),true);
                if(name.equals(exact.name())&&identical(name,exact))return exact;
            }catch(IOException unavailable){
                if(Thread.currentThread().isInterrupted())throw unavailable;
            }
        }
        return super.resolve(id,pin);
    }
    @Override void checkRequiredPin(Need need)throws IOException{
        // A fallback can introduce an exact requirement after we bound a
        // reusable root. Let select() invalidate that binding and preflight
        // the new pin before any transfer. Never displace a live consumer.
        if(reused.contains(need.id())&&!pinnedSelections.contains(need.id())&&
           files.values().stream().noneMatch(f->f.needs().stream().anyMatch(n->n.id().equals(need.id()))))return;
        String name=installedByProject.get(need.id());
        if(name!=null&&identifiedAt==evidenceGeneration()&&!need.pin().equals(upstream.get(name).str("id")))
            throw new PolicyBlocked("Requires "+need.id()+" "+need.pin()+" but preserving "+name);
    }
    private void checkPreserved(FileSpec f)throws IOException{
        guardGroup(f.id(),f.needs());
        // Unknown reverse constraints block every version. Check those first
        // so a filename collision cannot trigger a futile version search.
        for(var old:preserved.entrySet())if(old.getValue().uncertain&&
            (uncertainReverse(upstream.get(old.getKey()),f.id())||unresolvedTarget(verifiedHashes.get(old.getKey()),f.id())))
            throw new UnverifiedConstraint(old.getKey());
        String installedName=installedByProject.get(f.id());
        if(installedName!=null&&(!installedName.equals(f.name())||!identical(installedName,f)))
            throw new ExistingProject(installedName);
        if(ownership!=null&&!existing.containsKey(f.name())&&
           (ownership.links().containsKey(f.name())||ownership.overrideOwners().containsKey(f.name())||
            ownership.materialized().containsKey(f.name())))throw new PolicyBlocked("Reserved OneClient name");
        for(var old:existingProjects.entrySet()){
            Json version=upstream.get(old.getKey());
            if(old.getValue().contains(f.id())&&(!old.getKey().equals(f.name())||!identical(f.name(),f)))
                throw new ExistingProject(old.getKey());
            for(Need conflict:f.conflicts())if(old.getValue().contains(conflict.id())&&
                (conflict.pin().isEmpty()||!conflict.id().equals(version.str("project_id"))||conflict.pin().equals(version.str("id"))))
                throw new PolicyBlocked("Incompatible with preserved "+old.getKey());
            if(preserved.get(old.getKey()).uncertain){
                if(version.value()==null||uncertainReverseRecord(version))continue;
            }
            var deps=dependencies(version);
            for(Need conflict:deps.incompatible())if(conflict.id().equals(f.id())&&
                (conflict.pin().isEmpty()||conflict.pin().equals(f.version())))
                throw new PolicyBlocked("Conflict declared by "+old.getKey());
            for(Need need:deps.edges())if(need.id().equals(f.id())&&!need.pin().isEmpty()&&!need.pin().equals(f.version()))
                throw new PolicyBlocked(f.id()+" release "+need.pin()+" is pinned by "+old.getKey()+
                    ", but "+f.name()+" is release "+f.version());
        }
    }
    private boolean identical(String name,FileSpec file)throws IOException{
        if(file.hash().length()!=128)return false;
        return file.hash().equals(verifiedHashes.get(name));
    }
    private void preflight(FileSpec f)throws IOException{
        requireCompleteDiscovery();
        checkProject(f.id());
        checkRequirements(f.needs());
        checkArtifact(f.id(),f.version(),f.url());
        checkDigest(f.hash());
        checkPreserved(f);
        if(!f.name().matches("[^/\\\\:*?\"<>|\\p{Cntrl}]+\\.jar")||f.name().startsWith("."))throw skip("Unsafe filename");
    }
    private record CheckedJar(byte[] bytes,Mod mod){}
    // Scoped to prepareStable. The same byte[] backs a staged file and its
    // cache entry. Eviction costs a fresh check, never a skipped selection.
    private static final class VerifiedArchives {
        private final LinkedHashMap<FileSpec,CheckedJar> entries=new LinkedHashMap<>(64,0.75f,true);
        private final long limit=Math.min(256L<<20,Runtime.getRuntime().maxMemory()/8);
        private long bytes;
        int checks,hits;
        CheckedJar find(FileSpec file){
            CheckedJar hit=entries.get(file);
            if(hit!=null)hits++;
            return hit;
        }
        void save(FileSpec file,CheckedJar checked){
            if(checked.bytes.length>limit)return;
            CheckedJar prior=entries.put(file,checked);
            bytes+=checked.bytes.length-(prior==null?0:prior.bytes.length);
            while(bytes>limit||entries.size()>256)bytes-=entries.pollFirstEntry().getValue().bytes.length;
        }
    }
    private CheckedJar checkJar(FileSpec f)throws Exception{
        byte[] bytes=downloads.archive(f.url(),f.hash(),f.name(),f.size(),()->download(f));
        return new CheckedJar(bytes,inspectForLoader(bytes));
    }
    // Do not look ahead past a reservation, policy decision or graph change.
    // Recheck each result in selection order before using it in the plan.
    private void checkBatch(List<FileSpec> order,int start,Map<FileSpec,PreviewWork.Result<CheckedJar>> ready,
                            VerifiedArchives verified)
            throws IOException{
        var batch=new ArrayList<FileSpec>();
        var leaves=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var hashes=new HashSet<String>();
        for(int i=start;i<order.size()&&batch.size()+ready.size()<archiveBatch();i++){
            FileSpec f=order.get(i);
            if(inspected.containsKey(f.id()))continue;
            if(ready.containsKey(f)||files.get(f.id())!=f||names.contains(f.name())||!leaves.add(f.name())||!hashes.add(f.hash()))break;
            try{preflight(f);}catch(IOException|RuntimeException denied){break;}
            CheckedJar hit=verified.find(f);
            if(hit==null)batch.add(f);
            else ready.put(f,new PreviewWork.Result<>(hit,null));
        }
        requireCompleteDiscovery();
        if(identifiedAt!=evidenceGeneration())return;
        for(var f:batch)log.accept("Checking  "+f.name());
        verified.checks+=batch.size();
        var results=workers.batch(batch,this::checkJar);
        for(int i=0;i<batch.size();i++){
            FileSpec f=batch.get(i);
            var result=results.get(i);
            ready.put(f,result);
            if(result.failure()==null){
                String denied=blockedIdentity(result.value().mod());
                if(!denied.isEmpty())prohibit(f.hash(),denied);
                else verified.save(f,result.value());
            }
        }
    }
    private void stageFile(FileSpec f,PreviewWork.Result<CheckedJar> ready){
            String n=f.name();
            boolean reserved=false;
            try{
                preflight(f);
                if(existing.containsKey(n)&&identical(n,f)&&client(existing.get(n).meta)){
                    var origin=upstream.get(n);
                    if(preserved.get(n).uncertain||!f.id().equals(origin.str("project_id"))||
                       !f.version().equals(origin.str("id")))throw skip("Unverified preserved provider");
                    for(String project:existingProjects.get(n))requireAllowed(project);
                    checkCandidate(existing.get(n));
                    bindPayload(f.hash(),f.artifacts(),existing.get(n).nested());
                    inspectedRelease.put(f.id(),f);
                    inspected.put(f.id(),existing.get(n));reused.add(f.id());return;
                }
                if(!names.add(n))throw skip("Filename already present or reserved");
                reserved=true;
                if(ready==null)throw skip("Missing verified transfer");
                var checked=ready.get();
                byte[] bytes=checked.bytes();
                Mod mod=checked.mod();
                guardMod(mod);
                checkCandidate(mod);
                bindPayload(f.hash(),f.artifacts(),mod.nested());
                if(!client(mod.meta))throw skip("Not a verified client environment");
                for(var old:preserved.entrySet())if(old.getValue().uncertain)
                    for(Json previous:old.getValue().mod.closure)for(String field:List.of("depends","breaks","conflicts"))
                        if(!Collections.disjoint(previous.get(field).keys(),mod.offers.keySet()))
                            throw new UnverifiedConstraint(old.getKey());
                if(breaks(mod,mod)||incompatible(mod,runtimeOffers()))
                    throw skip("Conflict with game or runtime");
                if(!accepts(mod.meta.get("depends").get("minecraft"),game))throw skip("JAR rejects game "+game);
                for(var old:existing.entrySet()){
                    Mod b=old.getValue();
                    if(collides(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Preserving existing "+old.getKey());
                }
                for(var item:inspected.entrySet()){
                    Mod b=item.getValue();
                    if(collides(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Conflict with "+item.getKey());
                }
                staged.put(n,bytes);
                inspectedRelease.put(f.id(),f);
                inspected.put(f.id(),mod);
            }catch(Exception e){
                if(reserved)names.remove(n);
                if(e instanceof PolicyBlocked){
                    // A different version cannot change a preserved file's provenance.
                    if(e instanceof ExistingProject old){
                        if(selectInstalled(f,old.filename))return;
                    }else if(!(e instanceof UnverifiedConstraint)&&alternative(f,e.getMessage()))return;
                    policyFailures.add(f.id());
                }
                reject(f,"Check failed for "+n+" — "+Objects.toString(e.getMessage(),e.toString()));
            }
        }
    private boolean canReplaceSelection(FileSpec f){
        if(pinnedSelections.contains(f.id())||reused.contains(f.id())||!aliases.containsKey(f.id()))return false;
        for(var parent:files.values())for(var dep:parent.needs())
            if(dep.id().equals(f.id())&&!dep.pin().isEmpty())return false;
        return true;
    }
    // A different release of the same project cannot be installed alongside
    // this file. Look up its exact public release once, without a download.
    private boolean selectInstalled(FileSpec selected,String name){
        if(!canReplaceSelection(selected)||preserved.get(name).uncertain)return false;
        var origin=upstream.get(name);
        String id=selected.id(),version=origin.str("id");
        if(!id.equals(origin.str("project_id"))||version.isEmpty()||version.equals(selected.version())||
            unsuitable.getOrDefault(id,Set.of()).contains(version))return false;
        try{
            FileSpec exact=candidate(id,version,true);
            if(!exact.name().equals(name)||!exact.version().equals(version)||!identical(name,exact))return false;
            preflight(exact);
            unsuitable.computeIfAbsent(id,k->new HashSet<>()).add(selected.version());
            log.accept("Checking installed release  "+name);
            invalidateSelection(selected);
            files.put(id,exact);
            for(var dep:exact.needs())addDependency(dep);
            return true;
        }catch(IOException unavailable){
            log.accept("Cannot reuse "+name+" — "+unavailable.getMessage());
            return false;
        }
    }
    @Override boolean tryPolicyFallback(FileSpec f,String reason){
        var missing=new HashMap<String,String>();
        for(var need:f.needs())if(policyFailures.contains(need.id())&&!files.containsKey(need.id()))
            missing.put(need.id(),"");
        return alternative(f,reason,missing);
    }
    // Retry only an unpinned Modrinth candidate. Never relax the manifest
    // predicate or retry a failed download/hash check.
    boolean alternative(FileSpec f,String problem){
        return alternative(f,problem,Map.of());
    }
    private boolean alternative(FileSpec f,String problem,Map<String,String> unavailable){
        if(!canReplaceSelection(f))return false;
        var excluded=unsuitable.computeIfAbsent(f.id(),k->new HashSet<>());
        // An existing project can only be reused byte-for-byte. A different
        // release cannot fix a conflict with that same preserved installation.
        String installedName=installedByProject.get(f.id());
        if(installedName!=null)return selectInstalled(f,installedName);
        // Each attempt consumes a distinct release from the finite public list.
        if(!excluded.add(f.version()))return false;
        try{
            FileSpec next=unavailable.isEmpty()?candidate(f.id(),"",true):candidate(f.id(),"",true,unavailable);
            log.accept("SKIP release "+f.name()+"  "+problem+"  Trying "+next.name());
            invalidateSelection(f);
            files.put(next.id(),next);
            for(var dep:next.needs())addDependency(dep);
            return true;
        }catch(IOException e){return false;}
    }
    void prepare()throws Exception{
        if(loader.equals("forge"))fml=loaderVersion.split("[.]")[0];
        if(loader.equals("neoforge"))fml=LoaderManifest.neoFml(loaderVersion);
        if(attempted||identifiedAt>=0)throw skip("Create a new preview");
        try{
            long start=System.nanoTime();
            beginMatching(verifiedHashes.values());
            prefetchSelections();
            settleSelections();
            PreviewWork.checkpoint();
            log.accept("Release selection complete ("+elapsed(start)+"). Matching installed mods…");
            identifyExisting();
            PreviewWork.checkpoint();
            // Reconcile all discovered installed versions together before
            // downloading. Otherwise each superseded pin can replay the plan.
            if(files.values().stream().anyMatch(f->{
                String name=installedByProject.get(f.id());
                return name!=null&&!upstream.get(name).str("id").equals(f.version());
            })){
                log.accept("Reconciling selected releases with installed versions…");
                settleSelections();
                PreviewWork.checkpoint();
            }
            log.accept("Installed matching complete ("+elapsed(start)+"). Checking archives…");
            indexLocal(target);
            prepareStable();
            PreviewWork.checkpoint();
            log.accept("Checking final dependency order…");
            approvedOrder=publicationOrder();
            log.accept("Dependency checks complete ("+elapsed(start)+" since release selection began).");
        }catch(Exception failure){
            files.values().forEach(this::invalidateSelection);
            files.clear();
            throw failure;
        }
    }
    private static String elapsed(long start){
        return (System.nanoTime()-start)/1_000_000+" ms";
    }
    private void prepareStable()throws Exception{
        var verified=new VerifiedArchives();
        // A graph change must still pass preflight and payload checks again.
        var ready=new LinkedHashMap<FileSpec,PreviewWork.Result<CheckedJar>>();
        int refreshes=0;
        int previous;
        boolean retry;
        do{
            PreviewWork.checkpoint();
            retry=false;previous=files.size();
            prune();
            requireCompleteDiscovery();
            if(replayOrphanPins()){
                ready.clear();
                if(++refreshes>32)throw skip("Unstable surviving requests");
                retry=true;
                continue;
            }
            if(identifiedAt!=evidenceGeneration()){
                ready.clear();
                if(++refreshes>32)throw skip("Installed evidence did not stabilize");
                for(FileSpec selected:files.values())invalidateSelection(selected);
                identifyExisting();
                retry=true;
                continue;
            }
            var order=List.copyOf(files.values());
            ready.keySet().removeIf(f->files.get(f.id())!=f||inspected.containsKey(f.id()));
            for(int i=0;i<order.size();i++){
                var f=order.get(i);
                if(identifiedAt!=evidenceGeneration()){retry=true;break;}
                if(!files.containsKey(f.id())||inspected.containsKey(f.id()))continue;
                PreviewWork.checkpoint();
                if(!ready.containsKey(f))checkBatch(order,i,ready,verified);
                PreviewWork.checkpoint();
                if(identifiedAt!=evidenceGeneration()){retry=true;break;}
                stageFile(f,ready.remove(f));
                if(files.get(f.id())!=f){retry=true;break;}
            }
            if(retry)continue;
            Map<String,Set<String>> providers=new HashMap<>();
            Map<String,Provider> graph=new HashMap<>();
            preserved.forEach((name,p)->graph.put(name,blockedHashes.containsKey(verifiedHashes.get(name))?
                new Provider(p.mod,p.projects,p.requires,true):p));
            for(FileSpec f:files.values()){
                var edges=f.needs();
                graph.put("/"+f.id(),new Provider(inspected.get(f.id()),Set.of(f.id()),edges,blockedHashes.containsKey(f.hash())));
            }
            var modules=new BundledModules(graph);
            var excluded=restricted(graph,modules);
            var unavailable=unavailableProjects(graph,excluded);
            // Resolve the provider before downgrading its consumers. Recompute
            // exclusions after every change, including a definitive rejection.
            var blocked=files.values().stream().filter(f->excluded.contains("/"+f.id())).toList();
            if(!blocked.isEmpty()){
                FileSpec f=blocked.stream().filter(item->item.needs().stream()
                    .noneMatch(need->excluded.contains("/"+need.id()))).findFirst().orElse(blocked.getFirst());
                String reason=blockedDependency("/"+f.id(),graph,excluded);
                if(!alternative(f,reason,unavailable)){
                    log.accept("Cannot use "+f.name()+" — "+reason);
                    policyFailures.add(f.id());
                    reject(f,reason);
                }
                retry=true;
                continue;
            }
            prune();
            if(identifiedAt!=evidenceGeneration()||!inspected.keySet().containsAll(files.keySet())){retry=true;continue;}
            for(String id:files.keySet())provide(providers,inspected.get(id));
            existing.forEach((n,m)->{if(client(m.meta)&&!excluded.contains(n))provide(providers,m);});
            providers.putAll(runtimeOffers());
            checking: for(var f:List.copyOf(files.values()))for(Json meta:inspected.get(f.id()).closure){
                Json needed=meta.get("depends");
                for(String id:needed.keys()){
                    if(modules.select(id,needed.get(id),excluded,"/"+f.id())!=null)continue;
                    var versions=providers.getOrDefault(id,Set.of());
                    if(versions.isEmpty()||versions.stream().anyMatch(v->!accepts(needed.get(id),v))){
                        String problem=meta.str("id")+" requires "+id+" "+needed.str(id)+" found "+versions;
                        if(versions.size()==1&&meta==inspected.get(f.id()).meta&&alternative(f,problem)){
                            retry=true;break checking;
                        }
                        reject(f,problem);continue checking;
                    }
                }
            }
        }while(retry||previous!=files.size()||identifiedAt!=evidenceGeneration());
        verifyBindings();
        log.accept("Preview archives   "+verified.checks+" archive checks   /   "+verified.hits+
            " repeat checks reused   /   "+refreshes+" plan refreshes");
    }
    @Override void invalidateSelection(FileSpec previous){
        String id=previous.id();
        FileSpec bound=inspectedRelease.remove(id);
        inspected.remove(id);
        boolean kept=reused.remove(id);
        // A reused filename belongs to the original scan and stays reserved.
        if(bound!=null&&!kept&&staged.remove(bound.name())!=null)names.remove(bound.name());
    }
    private void verifyBindings()throws IOException{
        requireCompleteDiscovery();
        if(identifiedAt!=evidenceGeneration())throw skip("Installed evidence changed");
        if(!inspectedRelease.equals(files)||!inspected.keySet().equals(files.keySet())||
            !files.keySet().containsAll(reused))throw skip("Selection changed after inspection");
        for(FileSpec f:files.values()){
            checkDigest(f.hash());
            checkPreserved(f);
            verifyEmbedded(f.artifacts(),inspected.get(f.id()).nested());
            if(reused.contains(f.id())){
                if(!identical(f.name(),f)||existing.get(f.name())!=inspected.get(f.id()))
                    throw skip("Reused release changed");
            }else if(!staged.containsKey(f.name()))throw skip("Missing staged release");
        }
    }
    @Override void reject(FileSpec f,String reason){
        invalidateSelection(f);
        super.reject(f,reason);
    }
    static void publish(Path dest,byte[] bytes)throws IOException{
        publish(dest,bytes,()->{});
    }
    static void publish(Path dest,byte[] bytes,PinnedDirectory.Check check)throws IOException{
        try(var dir=new PinnedDirectory(dest.getParent());var source=new PinnedDirectory.Scratch(bytes)){
            dir.publish(dest.getFileName().toString(),source,check);
        }
    }
    void checkLauncher()throws IOException{
        if(target!=null&&target.oneClientData()!=null){
            if(ownership==null)throw skip("Missing OneClient ownership preview. Preview again.");
            SettingsInventory.requireGameClosed();
        }
    }
    // Update previews share the verified scan, including manifest membership,
    // package identity and link rechecks. They never publish through this object.
    String scannedHash(String name){return verifiedHashes.get(name);}
    Set<String> scannedProjects(String name){return existingProjects.getOrDefault(name,Set.of());}
    Map<String,Observed> scanProof(){return Map.copyOf(snapshot);}
    void verifyScan()throws IOException{
        if(!snapshot.equals(scan(false)))throw skip("Managed cluster changed during preview");
    }
    private void recheck()throws IOException{
        checkLauncher();
        if(target!=null&&target.nonFabric()){SettingsInventory.requireGameClosed();target.validateInstall();}
        else if(ownership!=null)target.revalidate();
        var expected=new TreeMap<>(snapshot);
        expected.putAll(installed);
        if(!expected.equals(scan(false)))throw skip("Target changed. Preview again");
        // A large mod scan may outlast a launcher edit. Check the registration and
        // ownership again before the exclusive clone, and after publication.
        if(ownership!=null){
            target.validateInstall();
            if(!ownership.equals(UpdateOwnership.preview(target)))throw skip("OneClient ownership changed. Preview again.");
        }
        checkLauncher();
    }
    // Validate the reachable graph by physical filename. A reused selection and
    // its preserved file are a single node. Only its write is omitted.
    private record Node(Mod mod,String project,String version,List<Need> needs,FileSpec selected){}
    private InstallPlan publicationOrder()throws Exception{
        verifyBindings();
        Map<String,Node> nodes=new TreeMap<>();
        Map<String,Provider> graph=new TreeMap<>();
        for(var entry:preserved.entrySet()){
            String name=entry.getKey();
            var p=entry.getValue();
            if(!client(p.mod.meta))continue;
            Json origin=upstream.get(name);
            nodes.put(name,new Node(p.mod,origin.str("project_id"),origin.str("id"),p.requires,null));
            graph.put(name,new Provider(p.mod,p.projects,p.requires,p.uncertain||blockedHashes.containsKey(verifiedHashes.get(name))));
        }
        for(FileSpec f:files.values()){
            checkProject(f.id());
            checkRequirements(f.needs());
            Mod mod=inspected.get(f.id());
            guardMod(mod);
            checkCandidate(mod);
            if(!reused.contains(f.id())){
                byte[] bytes=staged.get(f.name());
                if(bytes==null||!digest(bytes,128).equals(f.hash()))throw skip("Staging changed");
                graph.put(f.name(),new Provider(mod,Set.of(f.id()),f.needs(),false));
            }
            var needs=new LinkedHashSet<>(f.needs());
            if(reused.contains(f.id()))needs.addAll(preserved.get(f.name()).requires);
            nodes.put(f.name(),new Node(mod,f.id(),f.version(),List.copyOf(needs),f));
        }
        var modules=new BundledModules(graph);
        Set<String> unsafe=restricted(graph,modules);
        var levels=new HashMap<String,Integer>();
        var active=new LinkedHashSet<String>();
        var waves=new TreeMap<Integer,List<FileSpec>>();
        for(FileSpec f:files.values())visit(f.name(),nodes,unsafe,modules,levels,active,waves);
        var batches=new ArrayList<List<FileSpec>>();
        int total=0;
        for(var wave:waves.values()){
            total+=wave.size();
            for(int i=0;i<wave.size();i+=INSTALL_WIDTH)
                batches.add(List.copyOf(wave.subList(i,Math.min(i+INSTALL_WIDTH,wave.size()))));
        }
        return new InstallPlan(List.copyOf(batches),total);
    }
    // A preserved provider does not need a write but still carries the levels
    // of its prerequisites through to every consumer.
    private int visit(String name,Map<String,Node> nodes,Set<String> unsafe,BundledModules modules,
                      Map<String,Integer> levels,Set<String> active,Map<Integer,List<FileSpec>> waves)throws IOException{
        Integer known=levels.get(name);
        if(known!=null)return known;
        if(!active.add(name))throw skip("Dependency cycle "+active+" -> "+name);
        if(active.size()>256||unsafe.contains(name))throw skip("Unsafe or excessive dependency chain at "+name);
        Node node=nodes.get(name);
        checkRequirements(node.needs);
        if(node.selected==null||reused.contains(node.project)){
            // Revalidate preserved providers reached indirectly, including their
            // conflicts with other preserved files and the chosen runtime.
            if(incompatible(node.mod,runtimeOffers()))throw skip("Incompatible preserved runtime "+name);
            for(var other:nodes.entrySet())if(!other.getKey().equals(name)&&
                (breaks(node.mod,other.getValue().mod)||breaks(other.getValue().mod,node.mod)))
                throw skip("Preserved "+Target.loaderLabel(loader)+" conflict involving "+name);
            for(Need conflict:dependencies(upstream.get(name)).incompatible())
                for(var other:existingProjects.entrySet())if(!name.equals(other.getKey())&&other.getValue().contains(conflict.id())){
                    Json origin=upstream.get(other.getKey());
                    if(conflict.pin().isEmpty()||!conflict.id().equals(origin.str("project_id"))||
                        conflict.pin().equals(origin.str("id")))throw skip("Preserved upstream conflict involving "+name);
                }
        }
        Set<String> edges=new TreeSet<>();
        for(Need need:node.needs){
            var matches=nodes.entrySet().stream().filter(e->e.getValue().project.equals(need.id())).toList();
            if(matches.size()!=1||!need.pin().isEmpty()&&!need.pin().equals(matches.getFirst().getValue().version))
                throw skip("Missing or ambiguous upstream provider "+need.id()+" for "+name);
            edges.add(matches.getFirst().getKey());
        }
        Map<String,String> runtime=runtime();
        for(Json meta:node.mod.closure)for(String id:meta.get("depends").keys()){
            Json rule=meta.get("depends").get(id);
            if(runtime.containsKey(id)){
                if(!accepts(rule,runtime.get(id)))throw skip("Unsatisfied runtime "+id+" for "+name);
                continue;
            }
            String bundled=modules.select(id,rule,unsafe,name);
            if(bundled!=null){
                if(!name.equals(bundled))edges.add(bundled);
                continue;
            }
            Set<String> matches=new TreeSet<>();
            for(var other:nodes.entrySet())for(String offered:other.getValue().mod.offers.getOrDefault(id,Set.of())){
                if(!accepts(rule,offered))throw skip("Incompatible provider "+id+" for "+name);
                matches.add(other.getKey());
            }
            if(matches.size()!=1)throw skip("Missing or ambiguous "+Target.loaderLabel(loader)+" provider "+id+" for "+name+" (providers "+matches+")");
            if(!matches.contains(name))edges.addAll(matches);
        }
        int level=0;
        for(String child:edges)
            level=Math.max(level,visit(child,nodes,unsafe,modules,levels,active,waves));
        active.remove(name);
        if(node.selected!=null&&!reused.contains(node.selected.id())){
            level++;
            waves.computeIfAbsent(level,k->new ArrayList<>()).add(node.selected);
        }
        levels.put(name,level);
        return level;
    }

    private static final class Pending {
        final FileSpec file;
        PinnedDirectory.Scratch source;
        boolean attempted,published;
        Pending(FileSpec file){this.file=file;}
    }
    // Each task owns one slot. The coordinator alone updates the verified
    // snapshot, reports progress and decides whether the next batch may start.
    private final class Batch implements AutoCloseable {
        final List<Pending> slots;
        Batch(List<FileSpec> files){slots=files.stream().map(Pending::new).toList();}
        void commit(PreviewWork pool)throws Exception{
            var prepared=pool.batch(slots,slot->{
                FileSpec f=slot.file;
                byte[] bytes=staged.get(f.name());
                if(bytes==null||!digest(bytes,f.hash().length()).equals(f.hash()))throw skip("Staging changed");
                slot.source=new PinnedDirectory.Scratch(bytes);
                return true;
            });
            for(var result:prepared)result.get();
            for(var slot:slots){beforePublication(slot.file.name());directory.current();}
            recheck();
            var writes=pool.batch(slots,slot->{
                slot.attempted=true;
                directory.publish(slot.file.name(),slot.source,()->atExclusiveWrite(slot.file.name()));
                slot.published=true;
                return true;
            });
            // All writes have joined. Even if one failed, verify the files its
            // siblings created and report them before stopping the installation.
            var checks=pool.batch(slots,slot->{
                FileSpec f=slot.file;
                if(!slot.published)return null;
                var written=directory.find(f.name());
                if(written==null||!written.regular()||!ManagedJars.hash(directory.read(f.name(),written,LIMIT),"SHA-512").equals(f.hash()))
                    throw skip("Published file changed. Stop and review "+f.name());
                return new Observed(written,null,null,f.hash());
            });
            Exception failure=null;
            for(int i=0;i<slots.size();i++){
                String name=slots.get(i).file.name();
                try{
                    writes.get(i).get();
                    installed.put(name,checks.get(i).get());
                }catch(Exception e){
                    if(failure==null)failure=e;
                    else failure.addSuppressed(e);
                }
            }
            try{
                for(var slot:slots)if(installed.containsKey(slot.file.name()))afterPublication(slot.file.name());
                recheck();
            }catch(Exception changed){
                if(failure==null)throw changed;
                failure.addSuppressed(changed);
            }
            if(failure!=null)throw failure;
            int count=installed.size()-slots.size();
            for(var slot:slots)log.accept("INSTALLED  "+slot.file.name()+"   ("+(++count)+" / "+approvedOrder.total()+")");
        }
        public void close()throws IOException{
            IOException failure=null;
            for(var slot:slots)if(slot.source!=null)try{slot.source.close();}
            catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
            if(failure!=null)throw failure;
        }
    }
    synchronized void install()throws Exception{
        if(attempted)throw skip("Preview already consumed");
        attempted=true;
        recheck();
        if(approvedOrder==null||!approvedOrder.equals(publicationOrder()))throw skip("Missing or changed preview");
        Batch pending=null;
        try(var pool=new PreviewWork()){
            log.accept("Installing "+approvedOrder.total()+" files in "+approvedOrder.batches().size()+
                " groups, up to "+INSTALL_WIDTH+" at once. Checking the mods folder before and after each group.");
            for(var files:approvedOrder.batches()){
                pending=new Batch(files);
                try(var batch=pending){batch.commit(pool);}
                pending=null;
            }
            recheck();
        }catch(Exception failure){
            // No delete-by-identity primitive. Never roll back by filename.
            var uncertain=new ArrayList<String>();
            if(pending!=null)for(var slot:pending.slots)
                if(slot.attempted&&!installed.containsKey(slot.file.name()))uncertain.add(slot.file.name());
            String warning="Installation stopped. "+failure.getMessage()+
                "\nKeep the existing files and preview again. Verified "+installed.size()+" of "+approvedOrder.total()+" new files."+
                (uncertain.isEmpty()?"":"\nCheck possible additional writes "+uncertain+".")+
                "\nVerified writes "+installed.keySet()+".";
            log.accept(warning);
            throw new IOException(warning,failure);
        }
    }
    static String hotbar(Path src,Path root,String game)throws IOException{
        return hotbar(src,root,game,()->{});
    }
    static String hotbar(Path src,Path root,String game,PinnedDirectory.Check check)throws IOException{
        check.run();
        if(!Files.isRegularFile(src,NOFOLLOW_LINKS)||Files.size(src)>64000000)throw skip("Invalid source hotbar");
        Path dest=root.resolve("hotbar.nbt");
        byte[] bytes=Files.readAllBytes(src);
        Hotbar.verify(bytes,game);
        String suffix="-"+UUID.randomUUID()+".nbt";
        if(Files.exists(dest,NOFOLLOW_LINKS)){
            if(!Files.isRegularFile(dest,NOFOLLOW_LINKS)||Files.size(dest)>64000000)throw skip("Unsafe destination");
            if(Files.mismatch(src,dest)==-1)return "SKIP  Identical hotbar";
            Path backup=root.resolve("hotbar-backup"+suffix),candidate=root.resolve("hotbar-import"+suffix);
            publish(backup,Files.readAllBytes(dest),check);publish(candidate,bytes,check);
            return "PRESERVED hotbar.nbt   Backup "+backup+"   Candidate "+candidate;
        }
        publish(dest,bytes,check);return "INSTALLED  "+dest;
    }
    public synchronized void close()throws IOException{
        attempted=true;
        staged.clear();
        directory.close();
    }
}
