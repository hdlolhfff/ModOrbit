import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Offline loader and resolution coverage; every downloaded byte is a synthetic fixture.
class LoaderTests {
    static byte[] jar(String loader,String id,String language,String extra)throws IOException{
        var bytes=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(bytes)){
            zip.putNextEntry(new ZipEntry(loader.equals("neoforge")?"META-INF/neoforge.mods.toml":"META-INF/mods.toml"));
            zip.write(("""
                modLoader="javafml"
                loaderVersion="%s"
                license="Test"
                [[mods]]
                modId="%s"
                version="1.0.0"
                description='''
                A multiline description containing # and brackets [.
                '''
                %s
                """).formatted(language,id,extra).getBytes(UTF_8));
        }
        return bytes.toByteArray();
    }

    static String dependency(String owner,String mod,String range,String kind,String side,boolean forge){
        return """
            [[dependencies.%s]]
            modId="%s"
            versionRange="%s"
            %s
            side="%s"
            """.formatted(owner,mod,range,forge?"mandatory="+kind:"type=\""+kind+"\"",side);
    }

    static final class Offline extends Installer {
        final Map<String,byte[]> payloads=new HashMap<>();
        Offline(Path root,String game,String loader,String build,String fml)throws IOException{
            super(root,game,loader,s->{});
            loaderVersion=build;languageVersion=fml;javaVersion=game.startsWith("1.16")?"8":"21";
        }
        @Override byte[] download(FileSpec spec){return payloads.get(spec.id());}
        void offer(String id,byte[] bytes,Need... needs)throws Exception{
            files.put(id,new FileSpec(id,"v1",id+".jar","",digest(bytes,128),List.of(needs),List.of()));
            payloads.put(id,bytes);
        }
    }

    static void run(Path base)throws Exception{
        Tests.check(new MavenRange("[36,37)").accepts("36")&&!new MavenRange("[36,37)").accepts("37"),"Forge language range");
        Tests.check(new MavenRange("(,1.0],[1.2,)").accepts("1.2")&&!new MavenRange("(,1.0],[1.2,)").accepts("1.1"),"Maven range union");
        Tests.check(!Target.supportedCombination("1.16.5","neoforge")&&!Target.supportedCombination("1.21.11","ornithe"),"unavailable loader combinations");
        Path forge=Files.createDirectory(base.resolve("Forge-1.16.5"));
        try(var install=new Offline(forge,"1.16.5","forge","36.2.42","36")){
            install.offer("library",jar("forge","library","[36,37)",""));
            install.offer("app",jar("forge","app","[36,37)",
                dependency("app","library","[1.0,2)","true","BOTH",true)+
                dependency("app","forge","[36,37)","true","BOTH",true)+
                dependency("app","server_only","[1,)","true","SERVER",true)),new Resolver.Need("library","v1"));
            install.offer("wrongloader",jar("neoforge","wrongloader","[1,)",""));
            install.offer("wrongrange",jar("forge","wrongrange","[47,)",""));
            install.offer("missing",jar("forge","missing","[36,37)",dependency("missing","missinglib","[1,)","true","CLIENT",true)));
            install.prepare();
            Tests.check(install.files.keySet().equals(Set.of("app","library")),"Forge verifies loader, FML, required mod and client side: "+install.failed);
            install.install();
            Tests.check(Files.isRegularFile(install.mods.resolve("app.jar"))&&Files.isRegularFile(install.mods.resolve("library.jar"))
                && !Files.exists(install.mods.resolve("wrongloader.jar")),"Forge publishes only compatible JARs");
        }
        Path neo=Files.createDirectory(base.resolve("NeoForge-1.21.1"));
        try(var install=new Offline(neo,"1.21.1","neoforge","21.1.268","4.0.45")){
            install.offer("base",jar("neoforge","base","[4,5)",""));
            install.offer("client",jar("neoforge","client","[4,5)",
                dependency("client","neoforge","[21.1,21.2)","required","BOTH",false)+
                dependency("client","base","[1,2)","required","CLIENT",false)+
                dependency("client","unused","[3,)","optional","BOTH",false)));
            install.offer("optionalbad",jar("neoforge","optionalbad","[4,5)",
                dependency("optionalbad","base","[5,)","optional","BOTH",false)));
            install.offer("badgame",jar("neoforge","badgame","[4,5)",
                dependency("badgame","minecraft","[1.20.1,1.21)","required","BOTH",false)));
            install.offer("conflict",jar("neoforge","conflict","[4,5)",
                dependency("conflict","base","[1,)","incompatible","BOTH",false)));
            install.offer("forgeinstead",jar("forge","forgeinstead","[4,5)",""));
            install.prepare();
            Tests.check(install.files.keySet().equals(Set.of("base","client")),"NeoForge ranges, conflict and optional absence: "+install.failed);
            install.install();
            Tests.check(Files.isRegularFile(install.mods.resolve("client.jar"))&&!Files.exists(install.mods.resolve("forgeinstead.jar")),"NeoForge compatible publication");
        }
        Path olderNeo=Files.createDirectory(base.resolve("NeoForge-1.20.4"));
        try(var install=new Offline(olderNeo,"1.20.4","neoforge","20.4.253","2.0.17")){
            install.offer("legacyNeo",jar("forge","legacy_neo","[2,3)",
                dependency("legacy_neo","neoforge","[20.4,20.5)","required","BOTH",false)));
            install.offer("ambiguousLegacy",jar("forge","ambiguous_legacy","[2,3)",""));
            install.prepare();
            Tests.check(install.files.keySet().equals(Set.of("legacyNeo")),"early NeoForge TOML requires an explicit platform marker");
        }
        var resolver=new Resolver("1.20.1","forge");
        resolver.cache.put(Resolver.MR+"project/sample","{\"id\":\"sample\",\"slug\":\"sample\"}");
        String release="""
            {"id":"%s","project_id":"sample","game_versions":["%s"],"loaders":["%s"],
            "files":[{"filename":"sample.jar","hashes":{"sha512":"%s"}}]}
            """;
        String hash="a".repeat(128);
        resolver.cache.put(Resolver.MR+"project/sample/version","["+String.join(",",
            release.formatted("neo","1.20.1","neoforge",hash),release.formatted("wrong","1.20.4","forge",hash),
            release.formatted("exact","1.20.1","forge",hash))+"]");
        Tests.check(resolver.resolve("sample","").version().equals("exact"),"Modrinth exact game and loader filtering");
        Tests.blocked(()->resolver.resolve("sample","neo"),"wrong loader pinned release rejected");

        Path zero=Files.createDirectory(base.resolve("defaults-old"));
        var target=new Target(zero,"Old test","1.20.1","forge","47.4.32","17",zero.resolve("mods"),zero,null,"","","");
        Files.writeString(zero.resolve("options.txt"),"old options");
        Files.writeString(zero.resolve("hotbar.nbt"),"old hotbar");
        var skipped=GameDefaults.prepare(target,"1.20.1",zero);
        Tests.check(skipped.changes().isEmpty()&&skipped.report().size()==2&&skipped.report().stream().allMatch(
            line->line.contains("cannot safely downgrade")),"1.20.1 reports both files as unsafe to downgrade");
        skipped.install(()->{},s->{});
        Tests.check(Files.readString(zero.resolve("options.txt")).equals("old options")&&
            Files.readString(zero.resolve("hotbar.nbt")).equals("old hotbar"),"older target files preserved");
    }
}
