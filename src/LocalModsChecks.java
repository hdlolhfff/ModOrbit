import java.io.*;
import java.nio.file.*;
import java.util.*;

final class LocalModsChecks {
    private static String hash(byte[] bytes)throws IOException{return ManagedJars.hash(bytes,"SHA-512");}
    private static void local(Path home)throws Exception{
        Path support=home.resolve("support"),one=support.resolve("OneClient");
        Path target=Files.createDirectories(one.resolve("clusters/MOD/mods"));
        Path other=Files.createDirectories(one.resolve("clusters/sibling/mods"));
        Path downloads=Files.createDirectories(home.resolve("Downloads"));
        Path packages=Files.createDirectories(one.resolve("metadata/packages/mods/modrinth/PROJECT1/RELEASE1"));
        Path prism=Files.createDirectories(support.resolve("PrismLauncher/instances/test/.minecraft/mods"));
        byte[] mod=Tests.jar("library",""),wrong=mod.clone();
        wrong[0]^=1;
        String sha=hash(mod);
        Files.write(target.resolve("selected.jar"),mod);
        Files.write(downloads.resolve("ignored.jar.disabled"),mod);
        Files.write(downloads.resolve("original.jar"),wrong);
        Files.write(other.resolve("renamed.jar"),mod);
        Files.write(prism.resolve("prism.jar"),Tests.jar("prism",""));
        Files.write(packages.resolve("cached.jar"),Tests.jar("cached",""));
        Files.createSymbolicLink(downloads.resolve("link.jar"),target.resolve("selected.jar"));
        Files.createSymbolicLink(one.resolve("clusters/redirect"),one.resolve("clusters/MOD"));
        var index=LocalMods.scan(target,one,home,support,"1.21.11");
        Tests.check(index.count()==4,"skip selected, disabled and linked copies");
        var cache=new DownloadCache();cache.useLocal(index);
        var bytes=cache.archive("unused",sha,"original.jar",mod.length,()->{throw new AssertionError("unnecessary download");});
        Tests.check(Arrays.equals(mod,bytes),"renamed exact match beats same-size corrupt copy");
        for(Path file:List.of(packages.resolve("cached.jar"),prism.resolve("prism.jar"))){
            byte[] data=Files.readAllBytes(file);
            Tests.check(Arrays.equals(data,index.find(file.getFileName().toString(),-1,hash(data))),"filename lookup "+file);
        }
        Files.write(other.resolve("renamed.jar"),wrong);
        Tests.check(index.find("original.jar",mod.length,sha)==null,"changed local file rejected");
        Tests.check(Arrays.equals(cache.archive("unused",sha,"original.jar",mod.length,()->mod),mod),"fallback");
        Tests.blocked(()->cache.archive("unused",sha,"original.jar",mod.length,()->wrong),"fallback must verify");
        Tests.check(Arrays.equals(wrong,Files.readAllBytes(downloads.resolve("original.jar"))),"source unchanged");
        Tests.check(Arrays.equals(mod,Files.readAllBytes(target.resolve("selected.jar"))),"target unchanged");
    }
    static void providers(Path root)throws Exception{
        String dep=",\"depends\":{\"fabric-lifecycle-events-v1\":\"*\"}";
        for(boolean mismatch:List.of(false,true)){
            Path dir=Files.createDirectories(root.resolve("modules-"+mismatch).resolve("mods")).getParent();
            byte[] stable=Tests.versionedJar("fabric-lifecycle-events-v1","2.6.15+4ebb5c083e","");
            byte[] earlier=Tests.versionedJar("fabric-lifecycle-events-v1","2.6.15+4ebb5c0853",
                mismatch?",\"depends\":{\"java\":\">=17\"}":"");
            try(var t=new Tests(dir)){
                t.offer("P7dR8mSH",Tests.jar("fabric-api",dep,stable));
                t.offer("other",Tests.jar("second",dep,Tests.jar("first_child","",earlier),Tests.jar("second_child","",earlier)));
                if(mismatch)OneClientTests.reject(t::prepare,"ambiguous Fabric provider");
                else {t.prepare();Tests.check(t.files.size()==2,"Fabric build-only metadata differences");}
            }
        }
        byte[] module=Tests.jar("yumi_core",",\"provides\":[\"yumi-core\"]");
        String needs=",\"depends\":{\"yumi-core\":\"*\"}";
        for(boolean collision:List.of(false,true)){
            Path dir=Files.createDirectories(root.resolve("aliases-"+collision).resolve("mods")).getParent();
            try(var t=new Tests(dir)){
                t.offer("grass",Tests.jar("grass",needs,module));
                t.offer("lights",Tests.jar("lights",needs,collision?Tests.jar("different",",\"provides\":[\"yumi-core\"]"):module));
                if(collision)OneClientTests.reject(t::prepare,"ambiguous Fabric provider");
                else {t.prepare();Tests.check(t.files.size()==2,"alias of byte-identical shared module");}
            }
        }
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("modorbit-52").toRealPath();
        try{
            local(root);
            providers(root);
            Tests.providerPolicy(root);
            Tests.blocked(()->Resolver.readLimited(new ByteArrayInputStream(new byte[2]),1,-1),"oversized");
            Tests.blocked(()->Resolver.readLimited(new ByteArrayInputStream(new byte[2]),4,3),"truncated");
            System.out.println("PASS 5.2 local reuse, fallback, provider ordering and bounded reads");
        }finally{
            try(var paths=Files.walk(root)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);
            }
        }
    }
}
