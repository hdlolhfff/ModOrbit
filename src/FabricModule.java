import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.jar.Manifest;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Used only to order nested providers. Raw hashes remain authoritative for
// every download, embedded dependency, policy decision and install check.
record FabricModule(String raw,String content) {
    private static final int MAX=8<<20;
    static final class Budget { int remaining=64<<20; }
    // Fabric publishes identical code for a prerelease and its final game
    // build. Only normalize the build suffix of the top-level version field.
    // Verify the resulting JSON differs in no other field, including depends.
    private static byte[] buildLabel(byte[] bytes,Json meta)throws IOException{
        String version=meta.str("version");
        if(!version.matches("[0-9]+(?:[.][0-9]+)+[+][a-f0-9]{10}"))return bytes;
        String source=UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        String base=version.substring(0,version.indexOf('+'));
        String normalized=source.replaceFirst("(\"version\"\\s*:\\s*\")"+
            java.util.regex.Pattern.quote(version)+"\"", "$1"+base+"\"");
        if(source.equals(normalized))return bytes;
        Json changed=Json.fabricManifest(normalized);
        if(!base.equals(changed.str("version"))||!meta.keys().equals(changed.keys()))return bytes;
        for(String key:meta.keys())if(!key.equals("version")&&!meta.get(key).equals(changed.get(key)))return bytes;
        return normalized.getBytes(UTF_8);
    }
    static String fingerprint(ZipFile jar,Budget budget){return fingerprint(jar,budget,null);}
    static String fingerprint(ZipFile jar,Budget budget,Json meta){
        try(var digest=new FileDigest("SHA-512")){
            var entries=jar.stream().filter(e->!e.isDirectory()).sorted(Comparator.comparing(ZipEntry::getName)).toList();
            long size=0;
            for(var entry:entries){
                if(entry.getSize()<0||entry.getSize()>MAX)return null;
                size+=entry.getSize();
                if(size>MAX||size>budget.remaining)return null;
            }
            budget.remaining-=(int)size;
            boolean signed=jar.getEntry("META-INF/FABRIC1.SF")!=null&&jar.getEntry("META-INF/FABRIC1.RSA")!=null;
            for(var entry:entries){
                String name=entry.getName();
                if(signed&&(name.equals("META-INF/FABRIC1.SF")||name.equals("META-INF/FABRIC1.RSA")))continue;
                byte[] data=Installer.entry(jar,entry,(int)entry.getSize());
                if(data.length!=entry.getSize())return null;
                if(name.equals("META-INF/MANIFEST.MF")&&signed){
                    // Only strip per-entry signing digests. Refuse other entry-level settings.
                    var mf=new Manifest(new ByteArrayInputStream(data));
                    for(var attrs:mf.getEntries().values())
                        if(attrs.size()!=1||attrs.getValue("SHA-256-Digest")==null)return null;
                    int end=new String(data,java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n");
                    if(end<0)return null;
                    data=Arrays.copyOf(data,end+4);
                }
                if(meta!=null&&name.equals("fabric.mod.json"))data=buildLabel(data,meta);
                if(meta!=null&&name.equals("META-INF/MANIFEST.MF")){
                    var encoding=java.nio.charset.StandardCharsets.ISO_8859_1;
                    data=new String(data,encoding).replaceFirst(
                        "(?m)^(Fabric-Minecraft-Version: [0-9]+(?:[.][0-9]+)+)-(?:pre|rc)[0-9]+(?=\\r\\n)","$1").getBytes(encoding);
                }
                byte[] key=name.getBytes(UTF_8);
                digest.update(ByteBuffer.allocate(8).putInt(key.length).putInt(data.length).array());
                digest.update(key);
                digest.update(data);
            }
            return digest.finish();
        }catch(IOException|IllegalArgumentException malformed){
            return null; // Compare exact nested archives if normalization is unavailable.
        }
    }
}
