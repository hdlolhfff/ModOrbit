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
    Map<String,String> snapshot;
    Installer(Path root,String game,String loader,Consumer<String> log)throws IOException{
        super(game,loader);
        if(!loader.equals("fabric"))throw skip("Only Fabric targets are supported");
        this.root=root.toRealPath();mods=this.root.resolve("mods");this.log=log;
        for(Json entry:inventory())catalog.add(id(entry));
        snapshot=scan(true);
        stage=Files.createTempDirectory("modorbit-");
    }
    Map<String,String> scan(boolean inspect)throws IOException{
        Map<String,String> state=new TreeMap<>();
        if(!Files.exists(mods,NOFOLLOW_LINKS))return state;
        Target.validateMods(mods);
        try(var paths=Files.list(mods)){
            for(Path p:paths.toList()){
                String n=p.getFileName().toString();
                if(Files.isSymbolicLink(p))throw skip("Linked mod entry "+n);
                state.put(n,Files.size(p)+" "+Files.getLastModifiedTime(p));
                if(inspect){
                    names.add(n);
                    if(n.toLowerCase().endsWith(".jar.disabled")){log.accept("PRESERVE disabled (inactive)  "+n);continue;}
                    if(n.toLowerCase().matches(".*\\.jar(\\.disabled)?")){
                        try{existing.put(n,inspect(p));}
                        catch(Exception e){throw skip("Cannot exclude conflicts in "+n+" ("+e+")");}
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
    private final Set<String> catalog=new HashSet<>();
    private Map<String,String> activeByHash;

    // Dependencies outside the inventory can only reuse an active, verified release.
    @Override String candidateName(String project,String filename,String hash)throws IOException{
        if(catalog.contains(project))return filename;
        if(activeByHash==null){
            Map<String,String> index=new HashMap<>();
            for(var entry:existing.entrySet()){
                Path path=mods.resolve(entry.getKey());
                if(client(entry.getValue().meta())&&Files.size(path)<=LIMIT)
                    index.put(UpdateFiles.hash(path,"SHA-512"),entry.getKey());
            }
            activeByHash=index;
        }
        return activeByHash.get(hash);
    }
    byte[] download(FileSpec f)throws IOException{
        if(!catalog.contains(f.id()))throw skip("Outside inventory: "+f.id());
        return fetch(f.url(),LIMIT);
    }
    static byte[] entry(ZipFile zip,ZipEntry e,int max)throws IOException{
        try(var in=zip.getInputStream(e)){
            var bytes=in.readNBytes(max+1);
            if(bytes.length>max)throw skip("Oversized "+e.getName());
            return bytes;
        }
    }
    static Mod inspect(Path path)throws IOException{
        List<Json> closure=new ArrayList<>();
        Json meta=manifest(path,closure,0,new long[]{NESTED_LIMIT});
        Set<String> ids=identities(meta);
        return new Mod(ids,meta,closure);
    }
    static Set<String> identities(Json meta){
        Set<String> ids=new HashSet<>();
        ids.add(meta.str("id"));
        for(Json alias:meta.get("provides").list())ids.add(alias.toString());
        return ids;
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
                    try(var in=z.getInputStream(item);var out=Files.newOutputStream(temp)){
                        byte[] buffer=new byte[65536];
                        long remaining=item.getSize();
                        for(int size;(size=in.read(buffer))!=-1;){
                            remaining-=size;
                            if(remaining<0)throw skip("Oversized nested JAR "+item.getName());
                            out.write(buffer,0,size);
                        }
                        if(remaining!=0)throw skip("Truncated nested JAR "+item.getName());
                    }
                    manifest(temp,closure,depth+1,budget);
                }finally{Files.deleteIfExists(temp);}
            }
            return meta;
        }
    }
    static boolean overlap(Mod a,Mod b){return !Collections.disjoint(a.ids,b.ids);}
    String loaderVersion="",javaVersion="";
    static boolean accepts(Json rule,String version){
        try{return Versions.accepts(rule,version);}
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
                try{if(Versions.accepts(rule,v))return true;}
                catch(RuntimeException unknown){return true;}
            }
        }
        return false;
    }
    Set<String> reused=new HashSet<>();
    void stageFile(FileSpec f){
            String n=f.name();
            try{
                if(!n.matches("[^/\\\\:*?\"<>|\\p{Cntrl}]+\\.jar")||n.startsWith("."))throw skip("Unsafe filename");
                if(existing.containsKey(n)&&Files.size(mods.resolve(n))<=LIMIT&&
                    digest(Files.readAllBytes(mods.resolve(n)),f.hash().length()).equals(f.hash())&&client(existing.get(n).meta)){
                    inspected.put(f.id(),existing.get(n));reused.add(f.id());return;
                }
                if(!names.add(n))throw skip("Filename already present or reserved");
                log.accept("Checking  "+n);
                byte[] bytes=download(f);
                if(!digest(bytes,f.hash().length()).equals(f.hash()))throw skip("HASH MISMATCH");
                Path p=Files.write(stage.resolve(n),bytes,StandardOpenOption.CREATE_NEW);
                Mod mod=inspect(p);
                if(!client(mod.meta))throw skip("Not a verified client environment");
                if(breaks(mod,mod)||incompatible(mod,Map.of("minecraft",Set.of(game),"java",Set.of(javaVersion),"fabricloader",Set.of(loaderVersion))))
                    throw skip("Conflict with game or runtime");
                if(!accepts(mod.meta.get("depends").get("minecraft"),game))throw skip("JAR rejects game "+game);
                for(var old:existing.entrySet()){
                    Mod b=old.getValue();
                    if(overlap(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Preserving existing "+old.getKey());
                }
                for(var item:inspected.entrySet()){
                    Mod b=item.getValue();
                    if(overlap(mod,b)||breaks(b,mod)||breaks(mod,b))throw skip("Conflict with "+item.getKey());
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
            providers.put("java",Set.of(javaVersion));
            providers.put("minecraft",Set.of(game));
            providers.put("fabricloader",Set.of(loaderVersion));
            checking: for(var f:List.copyOf(files.values()))for(Json meta:inspected.get(f.id()).closure){
                Json needed=meta.get("depends");
                for(String id:needed.keys()){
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
    void install()throws Exception{
        if(!snapshot.equals(scan(false)))throw skip("Target changed. Preview again");
        if(files.isEmpty())return;
        if(!Files.exists(mods,NOFOLLOW_LINKS))Files.createDirectory(mods);
        Set<String> done=new HashSet<>(reused);
        for(var f:files.values())try{commit(f,done,new HashSet<>());}
        catch(Exception e){log.accept("ERROR  "+f.name()+"  "+e);}
    }
    void commit(FileSpec f,Set<String> done,Set<String> active)throws Exception{
        if(done.contains(f.id()))return;
        if(!active.add(f.id()))throw skip("Dependency cycle "+f.id());
        for(var n:f.needs())commit(files.get(n.id()),done,active);
        Mod current=inspected.get(f.id());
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
