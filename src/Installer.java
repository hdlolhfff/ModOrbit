import java.nio.file.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

class Installer extends Resolver implements AutoCloseable {
    private static final long NESTED_LIMIT = 256L * 1024 * 1024;
    record Mod(Set<String> ids,Json meta,List<Json> closure){}
    final Path root,mods,stage;
    final Consumer<String> log;
    Map<String,Mod> inspected=new LinkedHashMap<>();
    Map<String,Mod> existing=new LinkedHashMap<>();
    Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    final Path oneClientData;
    record Entry(ModEntry.Stamp stamp, ModEntry.State active) {}
    Map<String,Entry> snapshot;
    Installer(Path root,String game,String loader,Consumer<String> log)throws IOException{
        this(root,game,loader,log,null);
    }
    Installer(Path root,String game,String loader,Consumer<String> log,Path data)throws IOException{
        super(game,loader);
        oneClientData=data;
        if(!Target.supportedCombination(game,loader))throw skip("Unsupported Minecraft / loader combination: "+game+" "+loader);
        this.root=root.toRealPath();mods=this.root.resolve("mods");this.log=log;
        snapshot=scan(true);
        stage=Files.createTempDirectory("modorbit-");
    }
    Map<String,Entry> scan(boolean inspect)throws IOException{
        Map<String,Entry> state=new TreeMap<>();
        if(Files.notExists(mods,NOFOLLOW_LINKS))return state;
        Target.validateMods(mods);
        try(var paths=Files.list(mods)){
            for(Path p:paths.sorted().toList()){
                String n=p.getFileName().toString();
                String lower=n.toLowerCase(Locale.ROOT);
                if(inspect && !names.add(n))throw skip("Ambiguous mod filenames: "+n);
                if(lower.endsWith(".jar")){
                    var read=ModEntry.read(p,oneClientData,loader,game,inspect);
                    state.put(n,new Entry(read.state().location().entry(),read.state()));
                    if(inspect){
                        existing.put(n,read.mod());
                        if(read.state().location().protectedEntry())log.accept("READ ONLY  "+n+"  (linked or shared)");
                    }
                }else{
                    var attrs=ModEntry.attrs(p);
                    state.put(n,new Entry(new ModEntry.Stamp(attrs),null));
                    if(lower.endsWith(".jar.disabled")){
                        if(inspect)log.accept("PRESERVE disabled (inactive)  "+n);
                    }else if(attrs.isSymbolicLink()||attrs.isOther()){
                        throw skip("Unsupported linked or special entry in mods: "+n);
                    }
                }
            }
        }
        return state;
    }
    static String digest(byte[] data,int length)throws Exception{
        String algorithm=switch(length){case 128->"SHA-512";default->throw skip("Unsupported digest");};
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(data));
    }
    byte[] download(FileSpec f)throws IOException{
        requireAllowedFile(f);
        return downloadArtifact(f.id(),f.version(),f.url());
    }
    static byte[] entry(ZipFile zip,ZipEntry e,int max)throws IOException{
        try(var in=zip.getInputStream(e)){
            var bytes=in.readNBytes(max+1);
            if(bytes.length>max)throw skip("Oversized "+e.getName());
            return bytes;
        }
    }
    static Mod inspect(Path path,String loader,String game)throws IOException{
        List<Json> closure=new ArrayList<>();
        long[] budget={NESTED_LIMIT};
        if(loader.equals("fabric")){
            Json meta=manifest(path,closure,0,budget);
            return new Mod(identities(meta),meta,closure);
        }
        List<Json> top=forgeManifest(path,loader,game,closure,0,budget);
        Set<String> ids=new HashSet<>();
        for(Json meta:top)ids.addAll(identities(meta));
        return new Mod(ids,top.getFirst(),closure);
    }

    private static List<Json> forgeManifest(Path path,String loader,String game,List<Json> closure,int depth,long[] budget)
        throws IOException{
        if(depth>8||closure.size()>512)throw skip("Nested JAR limits exceeded");
        try(var zip=new ZipFile(path.toFile())){
            List<Json> direct=ForgeMetadata.mods(zip,loader,game);
            closure.addAll(direct);
            var embedded=zip.getEntry("META-INF/jarjar/metadata.json");
            if(embedded==null)return direct;
            var entries=Json.parse(new String(entry(zip,embedded,2000000),UTF_8)).get("jars");
            if(!(entries.value() instanceof List))throw skip("Invalid Jar-in-Jar metadata");
            Set<String> paths=new HashSet<>();
            for(Json item:entries.list()){
                String name=item.str("path");
                if(!name.matches("META-INF/jarjar/[a-zA-Z0-9_.+ -]+[.]jar")||!paths.add(name))
                    throw skip("Unsafe or duplicate Jar-in-Jar path");
                var jar=zip.getEntry(name);
                if(jar==null||jar.getSize()<0||(budget[0]-=jar.getSize())<0)throw skip("Invalid embedded Forge-family JAR: "+name);
                Path nested=Files.createTempFile("orbit-lib-",".tmp");
                try{
                    copyNested(zip,jar,nested);
                    boolean mod;
                    try(var library=new ZipFile(nested.toFile())){
                        mod=library.getEntry("META-INF/mods.toml")!=null||library.getEntry("META-INF/neoforge.mods.toml")!=null||
                            library.getEntry("fabric.mod.json")!=null;
                    }
                    if(mod)forgeManifest(nested,loader,game,closure,depth+1,budget);
                }finally{Files.deleteIfExists(nested);}
            }
            return direct;
        }
    }

    static Set<String> identities(Json meta){
        Set<String> ids=new HashSet<>();
        ids.add(meta.str("id"));
        for(Json alias:meta.get("provides").list())ids.add(alias.toString());
        return ids;
    }

    static void requireAllowedMod(Mod mod)throws IOException{
        if(mod.ids().contains(BAD_OPTIMIZATIONS_MOD)||mod.closure().stream()
            .anyMatch(meta->identities(meta).contains(BAD_OPTIMIZATIONS_MOD)))
            throw skip("JAR declares BadOptimizations.");
        if(mod.closure().stream().anyMatch(meta->meta.get("depends").keys().contains(BAD_OPTIMIZATIONS_MOD)))
            throw skip("JAR requires excluded mod BadOptimizations.");
    }
    static Json manifest(Path path,List<Json> closure,int depth,long[] budget)throws IOException{
        if(depth>8||closure.size()>512)throw skip("Nested JAR limits exceeded");
        try(var z=new ZipFile(path.toFile())){
            var e=z.getEntry("fabric.mod.json");
            if(e==null)throw skip("Unverified nested or top-level JAR without fabric.mod.json");
            Json meta=Json.parse(new String(entry(z,e,2000000),UTF_8));
            valid(meta.str("id"));
            if(meta.str("version").isBlank())throw skip("Missing provider version");
            if(meta.str("environment").equals("server"))return meta;
            if(!client(meta))throw skip("Unknown client environment");
            for(String key:List.of("depends","breaks","conflicts")){
                if(meta.keys().contains(key)&&!(meta.get(key).value() instanceof Map))throw skip("Malformed "+key);
            }
            if(meta.keys().contains("jars")&&!(meta.get("jars").value() instanceof List))throw skip("Invalid jars");
            closure.add(meta);
            for(Json child:meta.get("jars").list()){
                ZipEntry item=z.getEntry(child.str("file"));
                if(item==null||item.getSize()<0||(budget[0]-=item.getSize())<0)throw skip("Invalid nested JAR "+child);
                Path temp=Files.createTempFile("orbit-lib-",".tmp");
                try{
                    copyNested(z,item,temp);
                    manifest(temp,closure,depth+1,budget);
                }finally{Files.deleteIfExists(temp);}
            }
            return meta;
        }
    }
    private static void copyNested(ZipFile zip,ZipEntry item,Path temp)throws IOException{
        try(var in=zip.getInputStream(item);var out=Files.newOutputStream(temp)){
            byte[] buffer=new byte[65536];
            long remaining=item.getSize();
            for(int size;(size=in.read(buffer))!=-1;){
                remaining-=size;
                if(remaining<0)throw skip("Oversized nested JAR "+item.getName());
                out.write(buffer,0,size);
            }
            if(remaining!=0)throw skip("Truncated nested JAR "+item.getName());
        }
    }

    static boolean overlap(Mod a,Mod b){return !Collections.disjoint(a.ids,b.ids);}
    private boolean clashes(Mod a,Mod b){
        if(overlap(a,b))return true;
        if(loader.equals("fabric"))return false;
        Set<String> first=new HashSet<>();
        for(Json meta:a.closure)first.addAll(identities(meta));
        return b.closure.stream().anyMatch(meta->!Collections.disjoint(first,identities(meta)));
    }

    String loaderVersion="",javaVersion="",languageVersion="";
    static Map<String,Set<String>> runtimeProviders(String game,String loader,String build,String java,String language){
        var result=new HashMap<String,Set<String>>();
        result.put("minecraft",Set.of(game));
        result.put("java",Set.of(java));
        result.put(loader.equals("fabric")?"fabricloader":loader,Set.of(build));
        if(loader.equals("neoforge")&&game.equals("1.20.1"))result.put("forge",Set.of(build));
        if(!language.isBlank()){
            // Some launch metadata exposes the full FML build and some loaders
            // advertise its major as the Java language specification version.
            String major=language.split("[.]")[0];
            result.put("modorbit_fml",new HashSet<>(List.of(language,major)));
        }
        return result;
    }

    Map<String,Set<String>> runtimeProviders(){
        return runtimeProviders(game,loader,loaderVersion,javaVersion,languageVersion);
    }

    static String dependencyProblem(Json meta,Map<String,Set<String>> versions,boolean runtimeOnly) {
        for(String field:List.of("depends","optionalDepends")){
            Json needed=meta.get(field);
            for(String id:needed.keys()){
                if(runtimeOnly&&!Set.of("minecraft","java","fabricloader","forge","neoforge","modorbit_fml").contains(id))continue;
                var offered=versions.getOrDefault(id,Set.of());
                if(field.equals("optionalDepends")&&offered.isEmpty())continue;
                if(offered.isEmpty()||offered.stream().anyMatch(v->!accepts(needed.get(id),v)))
                    return meta.str("id")+" requires "+id+" "+needed.str(id)+" found "+offered;
            }
        }
        return "";
    }
    static boolean accepts(Json rule,String version){
        try{return rule.value() instanceof MavenRange range ? range.accepts(version) : Versions.accepts(rule,version);}
        catch(RuntimeException ex){return false;}
    }
    static void provide(Map<String,Set<String>> providers,Mod m){
        for(Json meta:m.closure)for(String id:identities(meta))
            providers.computeIfAbsent(id,k->new HashSet<>()).add(meta.str("version"));
    }
    static boolean client(Json meta){
        return meta.get("environment").value()==null||Set.of("*","client").contains(meta.str("environment"));
    }
    static boolean breaks(Mod a,Mod b){
        if(!client(a.meta)||!client(b.meta))return false;
        Map<String,Set<String>> versions=new HashMap<>();
        provide(versions,b);
        return incompatible(a,versions);
    }
    static boolean incompatible(Mod a,Map<String,Set<String>> versions){
        for(Json meta:a.closure)for(String field:List.of("breaks","conflicts"))for(String id:meta.get(field).keys()){
            if(!versions.containsKey(id))continue;
            Json rule=meta.get(field).get(id);
            if(rule.value()==null)return true;
            for(String v:versions.get(id)){
                if(v.isBlank()||rule.toString().isBlank()||rule.list().isEmpty()&&rule.value() instanceof List)return true;
                try{if(rule.value() instanceof MavenRange range?range.accepts(v):Versions.accepts(rule,v))return true;}
                catch(RuntimeException unknown){return true;}
            }
        }
        return false;
    }
    Set<String> reused=new HashSet<>();
    void stageFile(FileSpec f){
            String n=f.name();
            try{
                requireAllowedFile(f);
                if(!n.matches("[^/\\\\:*?\"<>|\\p{Cntrl}]+\\.jar")||n.startsWith("."))throw skip("Unsafe filename");
                if(existing.containsKey(n)&&snapshot.get(n).active().hash().equals(f.hash())&&client(existing.get(n).meta)){
                    Mod present=existing.get(n);
                    requireAllowedMod(present);
                    inspected.put(f.id(),present);reused.add(f.id());return;
                }
                if(!names.add(n))throw skip("Filename already present or reserved");
                log.accept("Checking  "+n);
                byte[] bytes=download(f);
                if(!digest(bytes,f.hash().length()).equals(f.hash()))throw skip("HASH MISMATCH");
                Path p=Files.write(stage.resolve(n),bytes,StandardOpenOption.CREATE_NEW);
                Mod mod=inspect(p,loader,game);
                requireAllowedMod(mod);
                if(!client(mod.meta))throw skip("Not a verified client environment");
                if(breaks(mod,mod)||incompatible(mod,runtimeProviders()))
                    throw skip("Conflict with game or runtime");
                for(Json meta:mod.closure){
                    String problem=dependencyProblem(meta,runtimeProviders(),true);
                    if(!problem.isBlank())throw skip(problem);
                }
                for(var old:existing.entrySet()){
                    Mod b=old.getValue();
                    if(clashes(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Preserving existing "+old.getKey());
                }
                for(var item:inspected.entrySet()){
                    Mod b=item.getValue();
                    if(clashes(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Conflict with "+item.getKey());
                }
                inspected.put(f.id(),mod);
            }catch(Exception e){reject(f,"Check failed for "+n+" — "+e);}
        }
    // Retry only an unpinned Modrinth candidate. Never relax the manifest
    // predicate or retry a failed download/hash check.
    boolean alternative(FileSpec f,String problem){
        if(reused.contains(f.id())||!aliases.containsKey(f.id()))return false;
        for(var parent:files.values())for(var dep:parent.needs())
            if(dep.id().equals(f.id())&&!dep.pin().isEmpty())return false;
        var excluded=unsuitable.computeIfAbsent(f.id(),k->new HashSet<>());
        if(excluded.size()>=12||!excluded.add(f.version()))return false;
        try{
            FileSpec next=candidate(f.id(),"",true);
            log.accept("SKIP release "+f.name()+"  "+problem+"  Trying "+next.name());
            inspected.remove(f.id());
            files.put(next.id(),next);
            for(var dep:next.needs())add(dep.id(),dep.pin());
            prune();
            for(var file:List.copyOf(files.values()))if(!inspected.containsKey(file.id()))stageFile(file);
            return true;
        }catch(IOException e){return false;}
    }
    void prepare()throws Exception{
        prune();
        for(var f:List.copyOf(files.values()))stageFile(f);
        int previous;
        boolean retry;
        do{
            retry=false;previous=files.size();
            prune();
            Map<String,Set<String>> providers=new HashMap<>();
            for(String id:files.keySet())provide(providers,inspected.get(id));
            existing.forEach((n,m)->{if(client(m.meta))provide(providers,m);});
            providers.putAll(runtimeProviders());
            checking: for(var f:List.copyOf(files.values()))for(Json meta:inspected.get(f.id()).closure){
                String problem=dependencyProblem(meta,providers,false);
                if(!problem.isBlank()){
                    if(meta==inspected.get(f.id()).meta&&alternative(f,problem)){
                        retry=true;break checking;
                    }
                    reject(f,problem);continue checking;
                }
            }
        }while(retry||previous!=files.size());
    }
    @Override void reject(FileSpec f,String reason){reused.remove(f.id());super.reject(f,reason);}
    static void publish(Path dest,byte[] bytes)throws IOException{
        Path temp=Files.createTempFile(dest.getParent(),".modorbit-",".part");
        try{
            Files.write(temp,bytes);
            Files.createLink(dest,temp);
        }finally{Files.deleteIfExists(temp);}
    }
    boolean hasProtectedMods(){
        return snapshot.values().stream().anyMatch(e->e.active()!=null && e.active().location().protectedEntry());
    }
    void verifyInstallTarget()throws IOException{
        if(!snapshot.equals(scan(false)))throw skip("Target changed. Preview again");
    }
    void install()throws Exception{
        verifyInstallTarget();
        if(files.isEmpty())return;
        if(!Files.exists(mods,NOFOLLOW_LINKS))Files.createDirectory(mods);
        Set<String> done=new HashSet<>(reused);
        for(var f:files.values())try{commit(f,done,new HashSet<>());}
        catch(Exception e){log.accept("ERROR  "+f.name()+"  "+e);}
    }
    void commit(FileSpec f,Set<String> done,Set<String> active)throws Exception{
        if(f==null)throw skip("Required dependency is missing from the approved plan");
        requireAllowedFile(f);
        if(done.contains(f.id()))return;
        Mod current=inspected.get(f.id());
        if(current==null)throw skip("JAR was not verified during preview");
        requireAllowedMod(current);
        if(!active.add(f.id()))throw skip("Dependency cycle "+f.id());
        for(var n:f.needs())commit(files.get(n.id()),done,active);
        for(Json child:current.closure)for(String dependency:child.get("depends").keys()){
            if(current.closure.stream().anyMatch(m->identities(m).contains(dependency)))continue;
            for(var other:files.values()){
                if(other.id().equals(f.id()))continue;
                var provider=inspected.get(other.id());
                if(provider.closure.stream().anyMatch(m->identities(m).contains(dependency))){commit(other,done,active);break;}
            }
        }
        active.remove(f.id());
        if(!Files.isDirectory(mods,NOFOLLOW_LINKS)||!root.toRealPath().equals(root))throw skip("Target changed");
        Target.validateMods(mods);
        byte[] bytes=Files.readAllBytes(stage.resolve(f.name()));
        if(!digest(bytes,f.hash().length()).equals(f.hash()))throw skip("Staging changed");
        publish(mods.resolve(f.name()),bytes);
        done.add(f.id());log.accept("INSTALLED  "+f.name());
    }
    static String hotbar(Path src,Path root,String game)throws IOException{
        if(!Files.isRegularFile(src,NOFOLLOW_LINKS)||Files.size(src)>64000000)throw skip("Invalid source hotbar");
        Path dest=root.resolve("hotbar.nbt");
        byte[] bytes=Files.readAllBytes(src);
        Hotbar.verify(bytes,game);
        String suffix="-"+UUID.randomUUID()+".nbt";
        if(Files.exists(dest,NOFOLLOW_LINKS)){
            if(!Files.isRegularFile(dest,NOFOLLOW_LINKS)||Files.size(dest)>64000000)throw skip("Unsafe destination");
            if(Files.mismatch(src,dest)==-1)return "SKIP  Identical hotbar";
            Path backup=root.resolve("hotbar-backup"+suffix),candidate=root.resolve("hotbar-import"+suffix);
            publish(backup,Files.readAllBytes(dest));publish(candidate,bytes);
            return "PRESERVED hotbar.nbt   Backup "+backup+"   Candidate "+candidate;
        }
        publish(dest,bytes);return "INSTALLED  "+dest;
    }
    public void close()throws IOException{
        try(var entries=Files.list(stage)){for(Path p:entries.toList())Files.deleteIfExists(p);}
        Files.delete(stage);
    }
}
