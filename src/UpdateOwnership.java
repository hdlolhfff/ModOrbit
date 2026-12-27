import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

record UpdateOwnership(String linkedPackHash, boolean takesBundles, Map<String,Link> links,
                       Map<String,String> materialized, Map<String,Set<String>> overrideOwners, List<PackWant> packWants) {
    private static final Path OVERRIDE_LOCK=Path.of(".oneclient","bundle_overrides.json");

    record Link(String hash,String bundle,String project,boolean enabled,boolean ambiguous,Set<String> projects){
        Link(String hash,String bundle,String project,boolean enabled,boolean ambiguous){
            this(hash,bundle,project,enabled,ambiguous,enabled&&!project.isBlank()?Set.of(project):Set.of());
        }
        Link competing(Link next){
            var possible=new TreeSet<>(projects);
            possible.addAll(next.projects());
            return new Link("","","",true,true,Set.copyOf(possible));
        }
    }
    record PackWant(String owner, String hash, String project) {}

    static UpdateOwnership read(Target target)throws IOException{return load(target,false);}
    static UpdateOwnership preview(Target target)throws IOException{return load(target,true);}
    private static UpdateOwnership load(Target target,boolean preview)throws IOException{
        if(target.oneClientData()==null || !target.clusterId().matches("[0-9]+"))
            throw new IOException("Select a registered OneClient cluster.");
        String query="""
            SELECT c.linked_modpack_hash, c.kind, c.takes_bundles, a.cluster_file_name, a.hash, a.bundle_name, a.enabled, a.package_id
            FROM clusters c LEFT JOIN cluster_artifacts a ON a.cluster_id=c.id
            WHERE c.id=%s ORDER BY a.cluster_file_name, a.hash
            """.formatted(target.clusterId());
        Path database=target.oneClientData().resolve(OneClient.DATABASE);
        var rows=preview?WindowsSqlite.preview(database,query,8):WindowsSqlite.read(database,query,8);
        if(rows.isEmpty())throw new IOException("OneClient no longer lists this cluster.");
        var cluster=rows.getFirst();
        boolean isolated=!cluster.get(1).equals("0");
        boolean takesBundles=!isolated||!cluster.get(2).equals("0");
        Map<String,Link> links=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for(var row:rows){
            String file=row.get(3);
            if(!isJar(file))continue;
            var next=new Link(row.get(4),row.get(5),row.get(7),row.get(6).equals("1"),false);
            // Disabled history at the same name is expected after a previous update.
            var previous=links.get(file);
            if(previous==null||!previous.enabled())links.put(file,next);
            else if(next.enabled())links.put(file,previous.competing(next));
        }
        var materialized=materialized(target.root().resolve(".oneclient-mods.json"),target.clusterId());
        Map<String,Set<String>> owners=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        readOverrides(target.root(),owners);
        if(!isolated&&target.hotbarRoot()==null)readOverrides(sharedDir(target),owners);
        return new UpdateOwnership(cluster.getFirst(),takesBundles,Collections.unmodifiableMap(links),
            Collections.unmodifiableMap(materialized),Collections.unmodifiableMap(owners),
            readPackWants(target.root().resolve(".oneclient/modpacks.json")));
    }

    static Path sharedDir(Target target)throws IOException{
        Path marker=target.root().resolve(".shared_group");
        if(Files.notExists(marker,NOFOLLOW_LINKS))return target.oneClientData().resolve(".minecraft");
        if(!Files.isRegularFile(marker,NOFOLLOW_LINKS)||Files.size(marker)>4096)
            throw new IOException("Cannot verify the OneClient shared-folder marker.");
        String name=Files.readString(marker).strip();
        if(name.isEmpty()||name.equals(".")||name.equals("..")||name.matches(".*[/\\\\:].*"))
            throw new IOException("Invalid OneClient shared-folder name.");
        try{return target.oneClientData().resolve("shared").resolve(name);}
        catch(InvalidPathException ex){throw new IOException("Invalid OneClient shared-folder name.",ex);}
    }

    private static Map<String,String> materialized(Path path,String clusterId)throws IOException{
        Map<String,String> entries=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Json json=readOwnershipFile(path,Map.class);
        if(json.value()==null)return entries;
        if(!clusterId.equals(json.str("cluster_id"))||!"1".equals(json.str("version"))||
            !(json.get("entries").value() instanceof List))
            throw new IOException("OneClient mods manifest belongs to a different cluster or format.");
        for(Json entry:json.get("entries").list()){
            String file=modFilename(entry.str("path"));
            if(file!=null)entries.merge(file,entry.str("hash"),(first,second)->"");
        }
        return entries;
    }

    private static Json readOwnershipFile(Path path,Class<?> type)throws IOException{
        if(Files.notExists(path,NOFOLLOW_LINKS))return new Json(null);
        if(!Files.isRegularFile(path,NOFOLLOW_LINKS)||!path.toRealPath().equals(path)||Files.size(path)>8*1024*1024)
            throw new IOException("Cannot verify OneClient ownership file: "+path);
        try{
            Json json=Json.parse(Files.readString(path),true);
            if(!type.isInstance(json.value()))throw new IllegalArgumentException("Unexpected JSON shape");
            return json;
        }catch(RuntimeException ex){throw new IOException("Invalid OneClient ownership file: "+path,ex);}
    }

    private static void readOverrides(Path root,Map<String,Set<String>> owners)throws IOException{
        Json lock=readOwnershipFile(root.resolve(OVERRIDE_LOCK),Map.class);
        Json bundles=lock.get("bundles");
        if(bundles.value()==null&&!lock.keys().contains("bundles"))return;
        if(!(bundles.value() instanceof Map))throw new IOException("Invalid OneClient override ownership in "+root);
        for(String owner:bundles.keys()){
            Json files=bundles.get(owner);
            if(owner.isBlank()||!(files.value() instanceof Map))
                throw new IOException("Invalid OneClient override ownership in "+root);
            for(String path:files.keys()){
                String file=modFilename(path);
                if(file==null)continue;
                Set<String> names=new TreeSet<>(owners.getOrDefault(file,Set.of()));
                names.add(owner);
                owners.put(file,Collections.unmodifiableSet(names));
            }
        }
    }

    private static List<PackWant> readPackWants(Path path)throws IOException{
        List<PackWant> wants=new ArrayList<>();
        for(Json pack:readOwnershipFile(path,List.class).list()){
            String owner=pack.str("bundle_name");
            Json entries=pack.get("wanted");
            if(owner.isBlank()||entries.value()!=null&&!(entries.value() instanceof List))
                throw new IOException("Invalid added-pack ownership in "+path);
            for(Json entry:entries.list()){
                String hash=entry.str("sha1");
                String project=entry.str("package_id");
                if(!hash.matches("[0-9a-fA-F]{40}")&&project.isBlank())
                    throw new IOException("Missing package identity in "+path);
                wants.add(new PackWant(owner,hash,project));
            }
        }
        return List.copyOf(wants);
    }

    private String wantedBy(String hash,String project){
        for(PackWant want:packWants){
            if(!hash.isBlank()&&want.hash().equalsIgnoreCase(hash)||!project.isBlank()&&want.project().equals(project))
                return "Required by added modpack ("+want.owner()+")";
        }
        return "";
    }

    private static String modFilename(String path){
        String normalized=path.replace('\\','/');
        if(!normalized.regionMatches(true,0,"mods/",0,5))return null;
        String file=normalized.substring(5);
        return isJar(file)&&!file.contains("/")?file:null;
    }

    private static boolean isJar(String name){return name.toLowerCase(Locale.ROOT).endsWith(".jar");}

    private static String ownerLabel(String bundle){
        if(bundle.equals("modpack")||bundle.equals("modpack:files"))return "Linked modpack";
        if(bundle.startsWith("modpack:"))return "Added modpack ("+bundle+")";
        return "OneClient bundle ("+bundle+")";
    }

    String managedBy(String name){
        var owners=overrideOwners.get(name);
        if(owners!=null)return "OneClient override lock: "+String.join(", ",owners);
        Link link=links.get(name);
        if(link==null)return "";
        if(link.ambiguous())return "Multiple enabled records in OneClient";
        if(!link.bundle().isBlank())return ownerLabel(link.bundle());
        String requested=wantedBy(link.hash(),link.project());
        if(!requested.isBlank())return requested;
        return linkedPackHash.isBlank()?"":"Linked modpack cluster (ownership unconfirmed)";
    }

    void checkObserved(String name,String actual)throws IOException{
        var link=links.get(name);
        String manifest=materialized.get(name);
        if(manifest!=null&&!manifest.equalsIgnoreCase(actual)||
           link!=null&&link.enabled()&&!link.ambiguous()&&!link.hash().equalsIgnoreCase(actual))
            throw new IOException("Contradictory OneClient hash for "+name);
    }
    String restriction(String file,Path original,String project)throws IOException{
        String managed=managedBy(file);
        if(managed.isEmpty()&&!packWants.isEmpty()){
            managed=wantedBy("",project);
            if(managed.isEmpty())managed=wantedBy(UpdateFiles.hash(original,"SHA-1"),"");
        }
        if(!managed.isEmpty())return "Managed or unresolved OneClient ownership: "+managed+".";
        Link link=links.get(file);
        if(link==null)return materialized.containsKey(file)?"OneClient file ownership is unresolved.":"";
        if(!link.enabled())return "Disabled in OneClient.";
        if(!link.hash().equalsIgnoreCase(materialized.getOrDefault(file,""))||
            !link.hash().equalsIgnoreCase(UpdateFiles.hash(original,"SHA-1")))
            return "The OneClient file record does not match the installed JAR.";
        return "";
    }

    String review(Target target){
        var text=new StringBuilder("ONECLIENT-MANAGED UPDATES\n\n")
            .append(target.name()).append(" (#").append(target.clusterId()).append(")   ")
            .append(target.game()).append(' ').append(target.loader()).append(' ').append(target.build())
            .append("\n").append(target.root()).append("\n\n");
        if(!target.issue().isBlank())text.append(target.issue()).append("\n\n");
        if(!linkedPackHash.isBlank())text.append("Linked pack: Use this cluster’s Settings → Modpack update in OneClient. ")
            .append("OneClient checks for a published pack release compatible with the cluster.\n\n");
        if(takesBundles)text.append("OneClient bundles: Review bundle changes in OneClient. ")
            .append("The launcher can also apply pending bundle changes at game launch.\n\n");
        var files=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        files.addAll(links.keySet());
        files.addAll(overrideOwners.keySet());
        int count=0;
        boolean addedPack=!packWants.isEmpty();
        for(String file:files){
            String owner=managedBy(file);
            if(owner.isBlank())continue;
            var link=links.get(file);
            text.append(file).append("   /   ").append(owner);
            if(link!=null&&!link.enabled())text.append("   /   disabled");
            text.append("\n");
            if(link!=null&&link.bundle().startsWith("modpack:"))addedPack=true;
            count++;
        }
        if(count==0)text.append("No managed JARs are recorded for this cluster.\n");
        if(addedPack)text.append("\nAdded packs are separate from the cluster’s linked pack. Review them in OneClient under the cluster’s added modpacks.\n");
        text.append("\nThis report shows local ownership. OneClient’s update commands do not provide an atomic, ")
            .append("reversible update of ownership, manifests and files. Managed updates must be performed in OneClient. ")
            .append("ModOrbit’s Check for updates and Apply updates cover independently verifiable mods.");
        return text.toString();
    }
}
