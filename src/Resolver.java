import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class Resolver {
    static final String MR="https://api.modrinth.com/v2/";
    static final String GH="https://api.github.com/repos/";
    static final int LIMIT=128*1024*1024;
    static byte[] fetch(String url,int limit)throws IOException{
        URI uri=URI.create(url);
        if(!"https".equals(uri.getScheme())||!Set.of("api.modrinth.com","cdn.modrinth.com","api.github.com","github.com","maven.meteordev.org","piston-meta.mojang.com").contains(uri.getHost()))
            throw new IOException("Untrusted URL "+url);
        URLConnection c=uri.toURL().openConnection();
        c.setConnectTimeout(10000);c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent","ModOrbit/1.0 (local desktop installer)");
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
    record FileSpec(String id,String version,String name,String url,String hash,List<Need> needs,List<Need> conflicts){}
    final String game,loader;
    Resolver(String game,String loader){this.game=game;this.loader=loader;}
    static String id(Json m){
        String u=m.str("url");
        if(u.startsWith("https://modrinth.com/mod/"))return u.substring(u.lastIndexOf('/')+1);
        return switch(m.str("name")){
            case "Baritone" -> u.contains("github")?"baritone":"meteor-baritone";
            case "Meteor Client" -> "meteor";
            case "Meteor+" -> "plus";
            default -> "unknown-"+m.str("name");
        };
    }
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
        if(!input.equals(key)&&!input.equalsIgnoreCase(project.str("slug")))throw skip("Project mismatch");
        aliases.put(input,key);
        aliases.put(key,key);
        return key;
    }
    FileSpec resolve(String id,String pin)throws IOException{
        if(id.equals("baritone")||id.equals("plus"))return github(id);
        if(id.equals("meteor"))return meteor();
        if(id.equals("meteor-baritone"))throw skip("CurseForge fork unverified. Standalone Baritone considered separately");
        if(id.startsWith("unknown-"))throw skip("No verified release feed for source entry");
        return candidate(id,pin,true);
    }
    Map<String,Set<String>> unsuitable=new HashMap<>();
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
                List<Need> required=new ArrayList<>(), incompatible=new ArrayList<>();
                for(Json d:v.get("dependencies").list()){
                    String type=d.str("dependency_type");
                    if(!Set.of("required","incompatible").contains(type))continue;
                    String project=d.str("project_id"),version=d.str("version_id");
                    if(project.isEmpty()&&!version.isEmpty())project=Json.parse(read(MR+"version/"+valid(version))).str("project_id");
                    (type.equals("required")?required:incompatible).add(new Need(valid(project),version));
                }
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
                return new FileSpec(id,v.str("id"),f.str("filename"),f.str("url"),hash,required,incompatible);
            }
        }
        throw skip("No verified unambiguous JAR for "+game+" / "+loader+(pin.isEmpty()?"":" pinned "+pin)+unavailable);
    }
    FileSpec github(String id)throws IOException{
        boolean bar=id.equals("baritone");
        if(!bar&&!loader.equals("fabric"))throw skip("Meteor+ requires Fabric");
        String repo=bar?"cabaletta/baritone":"MeteorClientPlus/MeteorPlus";
        for(int page=1;page<=5;page++){
            var releases=Json.parse(read(GH+repo+"/releases?per_page=100"+(page==1?"":"&page="+page))).list();
            for(Json r:releases){
                if("true".equals(r.str("draft")))continue;
                if(bar){
                    Matcher m=Pattern.compile("^For Minecraft ([0-9., and]+?)(?: only)?\\.(?:\\s|$)").matcher(r.str("body"));
                    if(!m.find()||!Arrays.asList(m.group(1).split("[, and]+")).contains(game))continue;
                }else if(!r.str("name").startsWith(game+" |"))continue;
                for(Json a:r.get("assets").list()){
                    String name=a.str("name");
                    if(!name.startsWith(bar?"baritone-standalone-"+loader+"-":"meteor-plus-")||!name.endsWith(".jar"))continue;
                    String hash=a.str("digest").replaceFirst("^sha256:","");
                    if(hash.isEmpty())for(Json sum:r.get("assets").list())if(sum.str("name").equals("checksums.txt"))
                        for(String line:read(sum.str("browser_download_url")).lines().toList()){
                            String[] parts=line.trim().split("\\s+");
                            if(parts.length==2&&parts[1].equals(name))hash=parts[0];
                        }
                    if(hash.matches("[a-f0-9]{40}|[a-f0-9]{64}"))
                        return new FileSpec(id,r.str("tag_name"),name,a.str("browser_download_url"),hash,
                            bar?List.of():List.of(new Need("meteor","")),List.of());
                }
            }
            if(releases.size()<100)break;
        }
        throw skip("No exact checksummed GitHub release for "+game+" / "+loader);
    }
    FileSpec meteor()throws IOException{
        if(!loader.equals("fabric"))throw skip("Meteor requires Fabric");
        String base="https://maven.meteordev.org/snapshots/meteordevelopment/meteor-client/"+game+"-SNAPSHOT/";
        Matcher m=Pattern.compile("<snapshotVersion>\\s*<extension>jar</extension>\\s*<value>([0-9.-]+)</value>").matcher(read(base+"maven-metadata.xml"));
        if(!m.find()||!m.group(1).startsWith(game+"-"))throw skip("No exact Meteor snapshot");
        String name="meteor-client-"+m.group(1)+".jar";
        String hash=read(base+name+".sha256").trim();
        if(!hash.matches("[a-f0-9]{64}"))throw skip("Missing Meteor SHA-256");
        return new FileSpec("meteor",m.group(1),name,base+name,hash,List.of(),List.of());
    }
    static List<Json> inventory()throws IOException{
        try(var in=Resolver.class.getResourceAsStream("/inventory.json")){return Json.parse(new String(in.readAllBytes(),UTF_8)).list();}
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
