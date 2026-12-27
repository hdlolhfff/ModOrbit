import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

final class ReleaseChecks {
    static String fingerprint(Path dir,boolean signed,int payload)throws Exception {
        Path path=Files.createTempFile(dir,"module",".jar");
        try {
            try(var out=new ZipOutputStream(Files.newOutputStream(path))){
                String manifest="Manifest-Version: 1.0\r\n\r\n";
                if(signed){
                    manifest+="Name: a.class\r\nSHA-256-Digest: fixture\r\n\r\n";
                    for(String name:List.of("FABRIC1.SF","FABRIC1.RSA")){
                        out.putNextEntry(new ZipEntry("META-INF/"+name));out.write(1);out.closeEntry();
                    }
                }
                out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                out.write(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();
                out.putNextEntry(new ZipEntry("a.class"));out.write(payload);out.closeEntry();
            }
            try(var jar=new ZipFile(path.toFile())){
                return FabricModule.fingerprint(jar,new FabricModule.Budget());
            }
        }finally{Files.deleteIfExists(path);}
    }
    public static void main(String[] args)throws Exception{
        var random=new Random(51);
        for(String name:List.of("SHA-512","SHA-1"))for(int size:new int[]{0,1,127,128,129,131073,1000000}){
            byte[] bytes=new byte[size];random.nextBytes(bytes);
            String expected=HexFormat.of().formatHex(MessageDigest.getInstance(name).digest(bytes));
            Tests.check(ManagedJars.hash(bytes,name).equals(expected),name+" size "+size);
        }
        var cache=new DownloadCache();cache.shareSession();
        byte[] original={1,2,3};
        String hash=ManagedJars.hash(original,"SHA-512");
        String url="https://example.invalid/test.jar";
        cache.archive(url,hash,original::clone);
        var repeat=new DownloadCache();repeat.shareSession();
        byte[] reused=repeat.archive(url,hash,()->{throw new AssertionError("unnecessary fetch");});
        Tests.check(Arrays.equals(original,reused),"session reuse");
        reused[0]=4;
        Tests.check(Arrays.equals(original,repeat.archive(url,hash,original::clone)),"replace corrupted bytes");
        Tests.blocked(()->repeat.archive(url,"0".repeat(128),original::clone),"wrong digest");
        Tests.blocked(()->repeat.archive(url+"2",hash,()->new byte[1]),"changed URL");
        cache.remember(url,"W/\"weak\"",original);
        Tests.check(cache.prior(url)==null,"no weak validators");
        cache.remember(url,"\"strong\"",original);
        Tests.check(Arrays.equals(repeat.confirmed(repeat.prior(url)),original),"confirmed metadata");
        Path temp=Files.createTempDirectory("module-check");
        try{
            String plain=fingerprint(temp,false,5);
            Tests.check(plain!=null&&plain.equals(fingerprint(temp,true,5)),"matching payload");
            Tests.check(!plain.equals(fingerprint(temp,true,6)),"different payload");
        }finally{Files.delete(temp);}
        System.out.println("PASS digest, cache and Fabric module checks");
    }
}
