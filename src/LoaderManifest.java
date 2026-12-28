import java.io.*;
import java.net.*;
import java.util.*;
import java.util.jar.Manifest;
import java.util.regex.*;
import java.util.zip.*;
import org.tomlj.*;
import org.apache.maven.artifact.versioning.ComparableVersion;
import static java.nio.charset.StandardCharsets.UTF_8;

// Translate native loader metadata to the same provider graph used for publication.
// No classes are loaded from a mod. Unknown requirement forms fail closed.
final class LoaderManifest {
    private static IOException invalid(String message){return new IOException(message);}
    static String neoFml(String build)throws IOException{
        if(!Target.buildMatches("neoforge",build))throw invalid("Check NeoForge build");
        // The FML language version is separate from the NeoForge build.
        var url=URI.create("https://maven.neoforged.net/releases/net/neoforged/neoforge/"+build+"/neoforge-"+build+".pom");
        var http=(HttpURLConnection)url.toURL().openConnection();
        http.setInstanceFollowRedirects(false);http.setConnectTimeout(10000);http.setReadTimeout(15000);
        http.setRequestProperty("User-Agent","ModOrbit/"+Diagnostics.VERSION);
        try{
            if(http.getResponseCode()!=200)throw invalid("Unable to verify NeoForge "+build+" loader metadata.");
            try(var in=http.getInputStream()){
                String pom=new String(Resolver.readLimited(in,2_000_000,http.getContentLengthLong()),UTF_8);
                var match=Pattern.compile("<groupId>net[.]neoforged[.]fancymodloader</groupId>\\s*<artifactId>loader</artifactId>\\s*<version>([0-9]+(?:[.][0-9]+)*)</version>").matcher(pom);
                if(!match.find())throw invalid("Missing NeoForge language loader version.");
                String fml=match.group(1);
                if(match.find())throw invalid("Ambiguous NeoForge language loader version.");
                return fml;
            }
        }finally{http.disconnect();}
    }
    record Range(String text,boolean inverse){
        Range{
            if(!text.isEmpty()&&!text.matches("\\[[^,\\[\\]()\\s]+\\]|[\\[(][^,\\[\\]()\\s]*,\\s*[^,\\[\\]()\\s]*[)\\]]"))
                throw new IllegalArgumentException("Unsupported Maven range "+text);
        }
        boolean matches(String version){
            if(version.isBlank())throw new IllegalArgumentException("Missing provider version");
            if(text.isEmpty())return !inverse;
            var value=new ComparableVersion(version);
            String[] ends=text.substring(1,text.length()-1).split(",",-1);
            String a=ends[0],b=ends[ends.length-1].strip();
            boolean lower=a.isEmpty()||value.compareTo(new ComparableVersion(a))>=(text.startsWith("[")?0:1);
            boolean upper=b.isEmpty()||value.compareTo(new ComparableVersion(b))<=(text.endsWith("]")?0:-1);
            return (lower&&upper)!=inverse;
        }
        public String toString(){return (inverse?"outside ":"")+text;}
    }
    private final String loader;
    private final List<Json> mods=new ArrayList<>();
    private final Set<String> projects=new HashSet<>(),ids=new HashSet<>();
    private final Map<Json,FabricModule> nested=new IdentityHashMap<>();
    private int count=256;
    private long remaining=256L<<20;
    private LoaderManifest(String loader){this.loader=loader;}
    static Installer.Mod inspect(byte[] data,String loader)throws IOException{
        var parser=new LoaderManifest(loader);
        var tree=new ArrayList<Resolver.Embedded>();
        try{
            parser.read(data,0,tree);
            if(parser.mods.isEmpty())throw invalid("Missing "+loader+" mod metadata");
            return new Installer.Mod(Set.copyOf(parser.ids),parser.mods.getFirst(),parser.mods,Set.copyOf(parser.projects),
                List.copyOf(tree),Collections.unmodifiableMap(parser.nested));
        }catch(RuntimeException ex){throw new IOException("Invalid "+loader+" manifest. "+ex.getMessage(),ex);}
    }
    private static String text(ZipFile zip,String name)throws IOException{
        return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(Installer.entry(zip,zip.getEntry(name),2_000_000))).toString();
    }
    private void read(byte[] data,int depth,List<Resolver.Embedded> tree)throws IOException{
        if(depth>8||--count<0)throw invalid("Nested JAR limit");
        try(var scratch=new PinnedDirectory.Scratch(data);var zip=new ZipFile(scratch.archive().toFile())){
            Set<String> paths=new HashSet<>();
            for(var entries=zip.entries();entries.hasMoreElements();)
                if(!paths.add(entries.nextElement().getName()))throw invalid("Duplicate JAR entry");
            var children=new ArrayList<String>();
            int start=mods.size();
            if(loader.equals("quilt")){
                if(paths.contains("quilt.mod.json"))quilt(Json.parse(text(zip,"quilt.mod.json"),true),children);
                else if(paths.contains("fabric.mod.json")){
                    var fabric=Installer.inspect(data);
                    mods.addAll(fabric.closure());projects.addAll(fabric.contentProjects());
                    nested.putAll(fabric.moduleHashes());tree.addAll(fabric.nested());
                }else throw invalid("Missing Quilt metadata");
            }else{
                String path=loader.equals("neoforge")?"META-INF/neoforge.mods.toml":"META-INF/mods.toml";
                if(!paths.contains(path)&&loader.equals("neoforge")&&paths.contains("META-INF/mods.toml"))
                    path="META-INF/mods.toml"; // legacy NeoForge
                if(paths.contains(path))forge(zip,path);
                else if(depth==0||paths.contains("fabric.mod.json")||paths.contains("META-INF/neoforge.mods.toml"))
                    throw invalid("Missing "+path);
                if(paths.contains("META-INF/jarjar/metadata.json")){
                    Json meta=Json.parse(text(zip,"META-INF/jarjar/metadata.json"),true);
                    if(!(meta.get("jars").value() instanceof List))throw invalid("Invalid JarJar descriptor");
                    for(Json child:meta.get("jars").list())children.add(child.str("path"));
                }
            }
            for(int i=start;i<mods.size();i++){
                Json m=mods.get(i);
                String id=Resolver.valid(m.str("id"));
                if(m.str("version").isBlank()||!Installer.client(m))throw invalid("Invalid client mod "+id);
                if(depth==0&&!nested.containsKey(m)){
                    for(String alias:Installer.identities(m))if(!ids.add(alias))throw invalid("Duplicate mod ID "+alias);
                }
                String project=Resolver.fabricProject(id);
                if(!project.isEmpty())projects.add(project);
                if(depth>0)nested.putIfAbsent(m,new FabricModule(ManagedJars.hash(data,"SHA-512"),null));
            }
            for(String path:children){
                var e=zip.getEntry(path);
                if(e==null||!path.endsWith(".jar")||e.getSize()<0||e.getSize()>Resolver.LIMIT||
                    (remaining-=e.getSize())<0)throw invalid("Unsafe nested archive");
                var bytes=Installer.entry(zip,e,(int)e.getSize());
                var sub=new ArrayList<Resolver.Embedded>();
                read(bytes,depth+1,sub);
                tree.add(new Resolver.Embedded(ManagedJars.hash(bytes,"SHA-512"),List.copyOf(sub)));
            }
        }
    }
    private static void put(Map<String,Object> rules,String key,Object value)throws IOException{
        if(rules.putIfAbsent(key,value)!=null)throw invalid("Ambiguous dependency "+key);
    }
    private void forge(ZipFile zip,String path)throws IOException{
        var doc=Toml.parse(text(zip,path));
        if(doc.hasErrors()||doc.getArray("mods")==null)throw invalid("Malformed "+path);
        String language=doc.getString("modLoader");
        if(language==null?loader.equals("forge"):!Set.of("javafml","lowcodefml").contains(language))
            throw invalid("Unsupported mod language "+language);
        var all=doc.getArray("mods");
        for(int i=0;i<all.size();i++){
            var mod=all.getTable(i);
            String id=mod.getString("modId"),version=mod.getString("version");
            if(id==null||!id.matches("[a-z][a-z0-9_]{1,63}"))throw invalid("Invalid mod ID");
            if("${file.jarVersion}".equals(version)){
                var entry=zip.getEntry("META-INF/MANIFEST.MF");
                if(entry==null)throw invalid("Missing manifest version");
                version=new Manifest(new ByteArrayInputStream(Installer.entry(zip,entry,1_000_000))).getMainAttributes().getValue("Implementation-Version");
            }
            if(version==null||version.contains("${"))throw invalid("Missing release version for "+id);
            Map<String,Object> required=new HashMap<>(),breaks=new HashMap<>();
            String range=doc.getString("loaderVersion");
            if(range!=null)put(required,"modorbit:fml",new Range(range,false));
            else if(loader.equals("forge"))throw invalid("Missing Forge loader range");
            String java=doc.getString("features."+id+".java_version");
            if(java!=null)put(required,"java",new Range(java,false));
            var deps=doc.getArray("dependencies."+id);
            for(int j=0;deps!=null&&j<deps.size();j++){
                var dep=deps.getTable(j);
                String other=dep.getString("modId"),side=dep.getString("side",()->"BOTH");
                if(side.equals("SERVER"))continue;
                if(!Set.of("BOTH","CLIENT").contains(side)||other==null)throw invalid("Invalid dependency for "+id);
                String type=dep.getString("type");
                if(type==null)type=Boolean.FALSE.equals(dep.getBoolean("mandatory"))?"optional":"required";
                var rule=new Range(dep.getString("versionRange",()->"").strip(),type.equals("optional"));
                switch(type){
                    case "required" -> put(required,other,rule);
                    case "optional","incompatible","discouraged" -> put(breaks,other,rule);
                    default -> throw invalid("Unknown dependency type "+type);
                }
            }
            if(loader.equals("neoforge")&&path.equals("META-INF/mods.toml")&&!required.containsKey("neoforge"))
                throw invalid("Missing legacy NeoForge dependency for "+id);
            mods.add(new Json(Map.of("id",id,"version",version,"depends",required,"breaks",breaks)));
        }
    }
    private void quilt(Json root,List<String> children)throws IOException{
        Json q=root.get("quilt_loader");
        if(root.get("minecraft").str("environment").equals("dedicated_server"))throw invalid("Server-only Quilt mod");
        Map<String,Object> meta=new HashMap<>();
        meta.put("id",q.str("id"));meta.put("version",q.str("version"));
        for(String kind:List.of("depends","breaks")){
            var rules=new HashMap<String,Object>();
            Json list=q.get(kind);
            if(list.value()!=null&&!(list.value() instanceof List))throw invalid("Invalid Quilt dependency list");
            for(Json item:list.list()){
                if(item.value() instanceof String s){put(rules,Resolver.valid(s),"*");continue;}
                if(!Set.of("id","versions","reason","optional").containsAll(item.keys()))throw invalid("Unsupported conditional Quilt dependency");
                if("true".equals(item.str("optional")))continue;
                var range=item.get("versions").value();
                if(range!=null&&!(range instanceof String||range instanceof List))throw invalid("Unsupported Quilt version range");
                put(rules,Resolver.valid(item.str("id")),range==null?"*":range);
            }
            meta.put(kind,rules);
        }
        for(var item:q.get("jars").list())children.add(item.toString());
        mods.add(new Json(meta));
    }
}
