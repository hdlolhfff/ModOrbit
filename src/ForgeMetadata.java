import java.io.*;
import java.util.*;
import java.util.jar.Manifest;
import java.util.regex.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Reads the documented Forge-family mod/dependency tables. Unsupported declarations
// fail closed rather than dropping a compatibility constraint.
final class ForgeMetadata {
    private static final Pattern SECTION=Pattern.compile("\\[\\[\\s*dependencies\\s*\\.\\s*(?:\"([a-z0-9_]+)\"|'([a-z0-9_]+)'|([a-z0-9_]+))\\s*]]");
    private static final Pattern FEATURES=Pattern.compile("\\[\\s*features\\s*\\.\\s*(?:\"([a-z0-9_]+)\"|'([a-z0-9_]+)'|([a-z0-9_]+))\\s*]");
    record Dependency(String owner,Map<String,String> values){}

    static List<Json> mods(ZipFile jar,String loader,String game) throws IOException {
        boolean neo=loader.equals("neoforge");
        boolean legacyNeo=neo&&Versions.parse(game).compareTo(Versions.parse("1.20.5"))<0;
        String descriptor=neo&&!legacyNeo?"META-INF/neoforge.mods.toml":"META-INF/mods.toml";
        ZipEntry file=jar.getEntry(descriptor);
        if(file==null)throw Resolver.skip("Missing "+descriptor+" for "+loader+" "+game);
        Map<String,String> global=new HashMap<>(),values=global;
        List<Map<String,String>> mods=new ArrayList<>();
        List<Dependency> dependencies=new ArrayList<>();
        Map<String,Map<String,String>> features=new HashMap<>();
        boolean featureTable=false;
        for(String line:statements(new String(Installer.entry(jar,file,2000000),UTF_8))){
            if(line.startsWith("[")){
                featureTable=false;
                var dependency=SECTION.matcher(line);
                var feature=FEATURES.matcher(line);
                if(line.matches("\\[\\[\\s*mods\\s*]]")){
                    values=new HashMap<>();
                    mods.add(values);
                }else if(dependency.matches()){
                    String id=sectionId(dependency);
                    values=new HashMap<>();
                    dependencies.add(new Dependency(id,values));
                }else if(feature.matches()){
                    featureTable=true;
                    String id=sectionId(feature);
                    values=new HashMap<>();
                    if(features.putIfAbsent(id,values)!=null)throw Resolver.skip("Duplicate Forge features table");
                }else{
                    String compact=line.replaceAll("\\s","");
                    if(compact.startsWith("[dependencies")||compact.startsWith("[[dependencies")||
                        compact.startsWith("[mods.")||compact.startsWith("[[mods.")||compact.startsWith("[features")||compact.startsWith("[[features"))
                        throw Resolver.skip("Unsupported mod or dependency table: "+line);
                    values=null;
                }
                continue;
            }
            if(values==null)continue;
            int eq=line.indexOf('=');
            if(eq<1)throw Resolver.skip("Malformed TOML declaration");
            String key=line.substring(0,eq).trim();
            if((key.startsWith("\"")&&key.endsWith("\""))||(key.startsWith("'")&&key.endsWith("'")))
                key=scalar(key);
            if(featureTable&&!key.equals("java_version"))throw Resolver.skip("Unsupported Forge runtime feature: "+key);
            if(!featureTable&&!Set.of("modLoader","loaderVersion","modId","version","type","mandatory","versionRange","side").contains(key))continue;
            if(values.putIfAbsent(key,scalar(line.substring(eq+1).trim()))!=null)
                throw Resolver.skip("Duplicate TOML property "+key);
        }
        String language=global.getOrDefault("modLoader","");
        if(!Set.of("javafml","lowcodefml").contains(language))throw Resolver.skip("Unsupported mod language loader: "+language);
        if(!global.containsKey("loaderVersion"))throw Resolver.skip("Missing FML language version range");
        MavenRange fml=new MavenRange(global.get("loaderVersion"));
        if(mods.isEmpty())throw Resolver.skip("No mod IDs in "+descriptor);
        List<Json> normalized=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        boolean neoMarker=false;
        for(var mod:mods){
            String id=Resolver.valid(mod.getOrDefault("modId",""));
            if(!id.matches("[a-z][a-z0-9_]*")||Set.of("java","minecraft","forge","neoforge","fabricloader","modorbit_fml").contains(id)||
                !ids.add(id))throw Resolver.skip("Duplicate, reserved or invalid JAR mod ID "+id);
            Map<String,Object> need=new HashMap<>(),optional=new HashMap<>(),breaks=new HashMap<>();
            if(!fml.expression().equals("*")&&!fml.expression().isEmpty())need.put("modorbit_fml",fml);
            String java=features.getOrDefault(id,Map.of()).get("java_version");
            Set<String> seen=new HashSet<>();
            for(Dependency dep:dependencies){
                if(!id.equals(dep.owner()))continue;
                Map<String,String> v=dep.values();
                String side=v.getOrDefault("side","BOTH");
                if(side.equals("SERVER"))continue;
                if(!Set.of("CLIENT","BOTH").contains(side))throw Resolver.skip("Unknown dependency side "+side);
                String provider=Resolver.valid(v.getOrDefault("modId",""));
                if(!seen.add(provider)||provider.equals("modorbit_fml"))throw Resolver.skip("Ambiguous dependency for "+provider);
                String type=v.get("type"), mandatory=v.get("mandatory");
                if(mandatory!=null){
                    if(!Set.of("true","false").contains(mandatory)||type!=null)throw Resolver.skip("Ambiguous dependency type for "+provider);
                    type=mandatory.equals("true")?"required":"optional";
                }
                MavenRange range=new MavenRange(v.getOrDefault("versionRange","*"));
                switch(type==null?"required":type){
                    case "required" -> {need.put(provider,range);if(provider.equals("neoforge"))neoMarker=true;}
                    case "optional" -> optional.put(provider,range);
                    case "incompatible" -> breaks.put(provider,range);
                    case "discouraged" -> { }
                    default -> throw Resolver.skip("Unsupported dependency type "+type);
                }
            }
            if(java!=null&&need.containsKey("java"))throw Resolver.skip("Multiple Java compatibility requirements");
            if(java!=null)need.put("java",new MavenRange(java));
            String version=mod.getOrDefault("version","");
            if(version.equals("${file.jarVersion}")){
                var manifest=jar.getEntry("META-INF/MANIFEST.MF");
                if(manifest!=null)try(var stream=jar.getInputStream(manifest)){
                    version=Objects.toString(new Manifest(stream).getMainAttributes().getValue("Implementation-Version"),"");
                }
                else version="";
            }
            if(version.isBlank()||version.contains("${"))throw Resolver.skip("Unresolved version for "+id);
            normalized.add(new Json(Map.of("id",id,"version",version,"depends",need,"optionalDepends",optional,"breaks",breaks)));
        }
        if(!ids.containsAll(features.keySet())||dependencies.stream().anyMatch(dep->!ids.contains(dep.owner())))throw Resolver.skip("Dependency table names an undeclared mod");
        if(legacyNeo&&!game.equals("1.20.1")&&!neoMarker)
            throw Resolver.skip("Legacy mods.toml does not declare a required NeoForge dependency");
        return normalized;
    }

    private static String sectionId(Matcher match){
        return match.group(1)!=null?match.group(1):match.group(2)!=null?match.group(2):match.group(3);
    }

    private static String scalar(String value) throws IOException {
        if(value.startsWith("'")&&value.endsWith("'")&&value.length()>=2)return value.substring(1,value.length()-1);
        if(value.startsWith("\"")&&!value.startsWith("\"\"\"")){
            Json parsed=Json.parse(value);
            if(parsed.value() instanceof String s)return s;
        }
        if(value.equals("true")||value.equals("false"))return value;
        throw Resolver.skip("Unsupported TOML value for mod metadata");
    }

    private static List<String> statements(String raw)throws IOException{
        String text=raw.startsWith("\uFEFF")?raw.substring(1):raw;
        List<String> result=new ArrayList<>();
        StringBuilder line=new StringBuilder();
        char quote=0;
        boolean triple=false;
        int brackets=0;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(quote!=0){
                line.append(c);
                if(quote=='"'&&c=='\\'&&i+1<text.length())line.append(text.charAt(++i));
                else if(c==quote&&(!triple||i+2<text.length()&&text.charAt(i+1)==c&&text.charAt(i+2)==c)){
                    if(triple){line.append(c).append(c);i+=2;}
                    quote=0;
                }
            }else if(c=='"'||c=='\''){
                quote=c;triple=i+2<text.length()&&text.charAt(i+1)==c&&text.charAt(i+2)==c;
                line.append(c);
                if(triple){line.append(c).append(c);i+=2;}
            }else if(c=='#'){
                while(i+1<text.length()&&text.charAt(i+1)!='\n')i++;
            }else if(c=='\n'&&brackets==0){
                if(!line.toString().isBlank())result.add(line.toString().strip());
                line.setLength(0);
            }else{
                if(c=='['||c=='{')brackets++;
                if(c==']'||c=='}')brackets--;
                if(brackets<0)throw Resolver.skip("Malformed TOML brackets");
                line.append(c);
            }
        }
        if(quote!=0||brackets!=0)throw Resolver.skip("Unterminated TOML metadata");
        if(!line.toString().isBlank())result.add(line.toString().strip());
        return result;
    }
}
