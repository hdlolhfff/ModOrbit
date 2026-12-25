import java.io.*;
import java.net.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class Resolver {
    static final String MR="https://api.modrinth.com/v2/";
    static final int LIMIT=128*1024*1024;
    static URLConnection connection(String url)throws IOException{
        URI uri=URI.create(url);
        if(!"https".equals(uri.getScheme())||!Set.of("api.modrinth.com","cdn.modrinth.com","piston-meta.mojang.com").contains(uri.getHost()))
            throw new IOException("Untrusted URL "+url);
        URLConnection c=uri.toURL().openConnection();
        c.setConnectTimeout(10000);c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent","ModOrbit/1.0 (local desktop installer)");
        return c;
    }
    static byte[] fetch(String url,int limit)throws IOException{
        return readResponse(connection(url),limit);
    }
    static byte[] readResponse(URLConnection c,int limit)throws IOException{
        try(var in=c.getInputStream()){
            byte[] data=in.readNBytes(limit+1);
            if(data.length>limit)throw new IOException("Size limit exceeded");
            return data;
        }
    }
    // Cache only across previews in the current process.
    Map<String,String> cache=new HashMap<>();
    String read(String url)throws IOException{
        if(!cache.containsKey(url))cache.put(url,new String(fetch(url,24000000),UTF_8));
        return cache.get(url);
    }
    void verifyGame()throws IOException{
        Json manifest=Json.parse(read("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
        if(manifest.get("versions").list().stream().noneMatch(v->game.equals(v.str("id"))&&"release".equals(v.str("type"))))
            throw skip("Not a confirmed Minecraft release "+game);
    }
    record Need(String id,String pin){}
    record Dependencies(List<Need> required,List<Need> incompatible){}
    Dependencies dependencies(Json version)throws IOException{
        var declarations=version.get("dependencies");
        if(declarations.value()!=null && !(declarations.value() instanceof List))
            throw skip("Invalid dependency metadata");
        List<Need> required=new ArrayList<>(), incompatible=new ArrayList<>();
        for(Json entry:declarations.list()){
            String type=entry.str("dependency_type");
            if(!Set.of("required","incompatible").contains(type))continue;
            String project=entry.str("project_id"),pin=entry.str("version_id");
            if(!pin.isEmpty())valid(pin);
            if(project.isEmpty()&&!pin.isEmpty())
                project=Json.parse(read(MR+"version/"+pin)).str("project_id");
            (type.equals("required")?required:incompatible).add(new Need(valid(project),pin));
        }
        return new Dependencies(required,incompatible);
    }
    record FileSpec(String id,String version,String name,String url,String hash,List<Need> needs,List<Need> conflicts){}
    final String game,loader;
    Resolver(String game,String loader){this.game=game;this.loader=loader;}
    static String id(Json m){
        String u=m.str("url");
        return u.substring(u.lastIndexOf('/')+1);
    }
    static final List<String> CATEGORIES=List.of("FPS","PvP","QoL");
    // These retired catalog projects must also stay out of transitive downloads.
    static final Set<String> EXCLUDED_PROJECTS=Set.of(
        "q4fx1eTg","TQTTVgYE","L0bOPIqR","jE0SjGuf","BS28IdgO","CWqLEOPt",
        "aEK1KhsC","C5ECgibq","TsB0rgEK","rynRpwv0");
    static IOException skip(String reason){return new IOException(reason);}
    static String valid(String id)throws IOException{
        if(!id.matches("[a-zA-Z0-9_-]+"))throw skip("Missing or unsafe project ID");
        return id;
    }
    Map<String,String> aliases=new HashMap<>();
    String canonical(String input)throws IOException{
        if(aliases.containsKey(input))return aliases.get(input);
        Json project=Json.parse(read(MR+"project/"+valid(input)));
        String key=valid(project.str("id"));
        if(EXCLUDED_PROJECTS.contains(key))throw skip("Project is excluded from this catalog");
        if(!input.equals(key)&&!input.equalsIgnoreCase(project.str("slug")))throw skip("Project mismatch");
        aliases.put(input,key);
        aliases.put(key,key);
        return key;
    }
    FileSpec resolve(String id,String pin)throws IOException{
        return candidate(id,pin,true);
    }
    Map<String,Set<String>> unsuitable=new HashMap<>();
    String candidateName(String project,String filename,String hash)throws IOException{return filename;}
    FileSpec candidate(String id,String pin,boolean checkPins)throws IOException{
        id=canonical(id);
        String url=MR+"project/"+valid(id)+"/version";
        Json data=Json.parse(read(url));
        if(!(data.value() instanceof List))throw skip("Invalid project response");
        String unavailable="";
        versions: for(Json v:data.list()){
            if(unsuitable.getOrDefault(id,Set.of()).contains(v.str("id")))continue;
            if(!id.equals(v.str("project_id"))||!v.get("game_versions").has(game)||!v.get("loaders").has(loader)
                ||(!pin.isEmpty()&&!pin.equals(v.str("id"))))continue;
            for(Json f:v.get("files").list()){
                if((!f.str("primary").equals("true")&&v.get("files").list().size()!=1)||!f.str("filename").endsWith(".jar"))continue;
                String hash=f.get("hashes").str("sha512");
                if(!hash.matches("[0-9a-f]{128}"))continue;
                String name=candidateName(id,f.str("filename"),hash);
                if(name==null){
                    unavailable=" — outside inventory, enable a compatible dependency in the launcher";
                    continue;
                }
                Dependencies deps=dependencies(v);
                List<Need> required=deps.required(), incompatible=deps.incompatible();
                // Only discard this candidate. Never mark a project globally
                // unsupported because another mod asks for an impossible pin.
                if(checkPins)for(Need dep:required)if(!dep.pin.isEmpty()){
                    var selected=files.get(dep.id);
                    if(selected!=null&&!dep.pin.equals(selected.version)){
                        unavailable=" conflicts with selected "+dep.id+" "+selected.version;
                        continue versions;
                    }
                    try{candidate(dep.id,dep.pin,false);}
                    catch(IOException e){
                        unavailable=" missing exact requirement "+dep.id+" "+dep.pin+" ("+e.getMessage()+")";
                        continue versions;
                    }
                }
                return new FileSpec(id,v.str("id"),name,f.str("url"),hash,required,incompatible);
            }
        }
        throw skip("No verified unambiguous JAR for "+game+" / "+loader+(pin.isEmpty()?"":" pinned "+pin)+unavailable);
    }
    static List<Json> inventory()throws IOException{
        try(var in=Resolver.class.getResourceAsStream("/inventory.json")){
            if(in==null)throw skip("Missing bundled inventory");
            var entries=Json.parse(new String(in.readAllBytes(),UTF_8)).list();
            for(Json entry:entries){
                if(!CATEGORIES.contains(entry.str("category")) ||
                    !entry.str("url").matches("https://modrinth[.]com/mod/[a-zA-Z0-9_-]+") ||
                    EXCLUDED_PROJECTS.contains(id(entry)))
                    throw skip("Unexpected project in bundled inventory");
            }
            return entries;
        }
    }
    Map<String,FileSpec> files=new LinkedHashMap<>();
    Map<String,String> failed=new LinkedHashMap<>();
    void add(String id,String pin){
        if(files.containsKey(id))return;
        try{
            var f=resolve(id,pin);
            failed.remove(id);failed.remove(f.id);
            files.putIfAbsent(f.id,f);
            for(var dep:f.needs)add(dep.id,dep.pin);
        }catch(Exception e){failed.put(id,e instanceof FileNotFoundException?"No upstream metadata at "+e.getMessage():e.toString());}
    }
    void prune(){
        for(var f:List.copyOf(files.values()))for(var n:f.conflicts){
            var other=files.get(n.id);
            if(other!=null&&(n.pin.isEmpty()||other.version.equals(n.pin)))reject(f,"Incompatible with "+other.name);
        }
        boolean changed;
        do{
            changed=false;
            for(var f:List.copyOf(files.values()))for(var n:f.needs){
                var other=files.get(n.id);
                if(other==null||(!n.pin.isEmpty()&&!other.version.equals(n.pin))){
                    reject(f,"Missing dependency "+n.id+" "+n.pin);changed=true;break;
                }
            }
        }while(changed);
    }
    void reject(FileSpec f,String reason){files.remove(f.id);failed.put(f.id,reason);}
}
