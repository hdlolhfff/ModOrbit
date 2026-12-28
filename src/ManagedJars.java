import java.io.*;
import java.nio.file.*;
import java.util.*;


final class ManagedJars {
    record Verified(Path destination,PinnedDirectory.Stamp file,byte[] bytes,String sha1) {}
    private final PinnedDirectory.Stamp manifestId;
    private final Path data,manifest;
    private final String clusterId;
    private List<List<String>> activeArtifacts;
    private final Map<String,String> entries=new HashMap<>();
    private final byte[] original;

    static ManagedJars open(Target target,Path mods)throws IOException{
        if(target==null||target.oneClientData()==null||!target.clusterId().matches("[0-9]+")||
            !target.issue().isBlank()||!Target.supportedLoader(target.loader())||
            !mods.equals(target.mods())||!mods.equals(target.root().resolve("mods"))||
            !target.root().getParent().equals(target.oneClientData().resolve(OneClient.CLUSTERS))||
            !target.root().toRealPath().equals(target.root()))
            throw new IOException("Linked mod outside a registered OneClient cluster");
        return new ManagedJars(target);
    }

    private ManagedJars(Target target)throws IOException{
        data=target.oneClientData();
        clusterId=target.clusterId();
        manifest=target.root().resolve(".oneclient-mods.json");
        try(var dir=new PinnedDirectory(target.root())){
            manifestId=dir.find(manifest.getFileName().toString());
            if(manifestId==null||!manifestId.regular())throw new IOException("Missing or redirected OneClient manifest");
        }
        original=readManifest();
        try{
            Json json=Json.parse(java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(
                java.nio.ByteBuffer.wrap(original)).toString(),true);
            if(!"1".equals(json.str("version"))||!target.clusterId().equals(json.str("cluster_id"))||
                !(json.get("entries").value() instanceof List))
                throw new IOException("Wrong OneClient manifest version or cluster");
            Set<String> seen=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for(Json entry:json.get("entries").list()){
                String path=entry.str("path"),hash=entry.str("hash");
                if(!path.matches("mods/[^/\\\\:\\p{Cntrl}]+(?i:[.]jar)")||
                    !hash.matches("[0-9a-fA-F]{40}")||!seen.add(path))
                    throw new IOException("Invalid or ambiguous OneClient mod record: "+path);
                entries.put(path.substring(5),hash);
            }
        }catch(RuntimeException ex){throw new IOException("Invalid OneClient manifest",ex);}
    }

    private byte[] readManifest()throws IOException{
        try(var dir=new PinnedDirectory(manifest.getParent())){
            return dir.read(manifest.getFileName().toString(),manifestId,8*1024*1024);
        }
    }

    PinnedDirectory.Stamp manifestId(){return manifestId;}

    static void exactNames(Set<String> expected,Set<String> observed)throws IOException{
        // Never inherit a case-insensitive comparator from a caller.
        if(!new HashSet<>(observed).containsAll(expected))
            throw new IOException("Missing manifest-owned OneClient JAR or case mismatch");
    }
    String recheck(Set<String> observed)throws IOException{
        exactNames(entries.keySet(),observed);
        if(!Arrays.equals(original,readManifest()))throw new IOException("OneClient manifest changed during scan");
        return hash(original,"SHA-512");
    }

    static String hash(byte[] bytes,String algorithm)throws IOException{
        try(var digest=new FileDigest(algorithm)){
            digest.update(bytes);
            return digest.finish();
        }
    }

    String checkBytes(String name,byte[] bytes)throws IOException{
        String expected=entries.get(name);
        if(expected==null&&entries.keySet().stream().anyMatch(name::equalsIgnoreCase))
            throw new IOException("Case-mismatched managed JAR");
        if(expected==null)return null;
        String actual=hash(bytes,"SHA-1");
        if(!expected.equalsIgnoreCase(actual))throw new IOException("OneClient hash mismatch: "+name);
        return actual;
    }

    private static IOException untrusted(String name,String reason){
        return new IOException("Untrusted OneClient link for "+SettingsIdentity.display(name)+" — "+reason);
    }

    // OneLauncher store/download.rs caches external JARs by the first 16 hex
    // digits of their SHA-1. Derive the path independently of the symlink.
    // The registry is evidence only. Never open a path supplied by a DB row.
    private String verifyExternalRecord(String name,Path dest,Path external)throws IOException{
        String hash=entries.get(name).toLowerCase(Locale.ROOT);
        Path expected=external.resolve(hash.substring(0,16)).resolve(name);
        if(!dest.equals(expected))throw untrusted(name,"external cache path does not match the manifest hash");
        if(activeArtifacts==null){
            String query="""
                SELECT c.cluster_file_name, c.hash, a.content_type, a.path, a.size_bytes
                FROM cluster_artifacts c LEFT JOIN artifacts a ON a.hash=c.hash
                WHERE c.cluster_id=%s AND c.enabled=1
                """.formatted(clusterId);
            try{
                activeArtifacts=WindowsSqlite.preview(data.resolve(OneClient.DATABASE),query,5);
            }catch(InterruptedIOException cancelled){throw cancelled;}
            catch(IOException failure){
                throw new IOException("Cannot verify the OneClient record for "+SettingsIdentity.display(name)+
                    " — "+failure.getMessage(),failure);
            }
        }
        var matches=activeArtifacts.stream().filter(row->name.equalsIgnoreCase(row.get(0))).toList();
        if(matches.size()!=1)throw untrusted(name,"expected one enabled OneClient file record");
        var row=matches.getFirst();
        if(!name.equals(row.get(0))||!hash.equalsIgnoreCase(row.get(1))||!"0".equals(row.get(2))||
           !data.relativize(expected).toString().equals(row.get(3)))
            throw untrusted(name,"OneClient file record disagrees with the link or manifest");
        return row.get(4);
    }

    Verified verify(PinnedDirectory dir,String name,PinnedDirectory.Stamp link,PinnedDirectory.Check hook)throws IOException{
        if(!entries.containsKey(name))throw new IOException("Unrecorded OneClient link: "+SettingsIdentity.display(name));
        Path dest=dir.link(name,link);
        Path packages=data.resolve("metadata/packages/mods");
        Path local=packages.resolve("local/imported"),remote=packages.resolve("modrinth");
        Path external=packages.resolve("local/external");
        if(!dest.isAbsolute()||!dest.equals(dest.normalize()))
            throw untrusted(name,"expected an absolute path without traversal");
        if(!dest.startsWith(packages))throw untrusted(name,"destination is outside the OneClient mod cache");
        if(!dest.getFileName().toString().equals(name))throw untrusted(name,"cached filename differs from the mod name");
        boolean bundled=dest.startsWith(external);
        if(!bundled&&!(dest.startsWith(local)&&dest.getNameCount()==local.getNameCount()+2||
                       dest.startsWith(remote)&&dest.getNameCount()==remote.getNameCount()+3))
            throw untrusted(name,"unsupported cache layout "+SettingsIdentity.display(packages.relativize(dest).toString()));
        String expectedSize=bundled?verifyExternalRecord(name,dest,external):"";
        try(var parent=new PinnedDirectory(dest.getParent())){
            var stamp=parent.find(name);
            if(bundled&&(stamp==null||!stamp.regular()||stamp.links()!=1||!parent.names().contains(name)))
                throw untrusted(name,"missing, linked or renamed external cache file");
            if(!expectedSize.isEmpty()&&!expectedSize.equals(Long.toString(stamp.size())))
                throw untrusted(name,"cached file size differs from the OneClient record");
            byte[] bytes=parent.read(name,stamp,Resolver.LIMIT,hook);
            String sha1=checkBytes(name,bytes);
            if(!dest.equals(dir.link(name,link)))throw new IOException("OneClient link changed: "+name);
            parent.require(name,stamp);
            parent.current();
            return new Verified(dest,stamp,bytes,sha1);
        }
    }
}
