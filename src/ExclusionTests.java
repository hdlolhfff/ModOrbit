import java.io.IOException;
import java.nio.file.*;
import java.util.*;

class ExclusionTests {
    private static final String BLOCKED="g96Z4WVZ";
    private static final String SAFE="SAFE0001";

    private static class Offline extends Installer {
        int requests,downloads;
        byte[] payload;
        Offline(Path root,String game,String loader)throws IOException{super(root,game,loader,s->{});}
        @Override String read(String url)throws IOException{
            requests++;
            if(!cache.containsKey(url))throw skip("Unexpected fixture request "+url);
            return cache.get(url);
        }
        @Override byte[] fetchArtifact(String url){downloads++;return payload;}
    }

    private static String url(String project){
        return "https://cdn.modrinth.com/data/"+project+"/versions/release/unrelated.jar";
    }

    private static byte[] jar(String loader,String id)throws IOException{
        return loader.equals("fabric")?Tests.jar(id,""):LoaderTests.jar(loader,id,"[1,)","");
    }

    private static void blocked(Tests.Action action)throws Exception{
        try{action.run();}
        catch(IOException ex){
            Tests.check(ex.getMessage().contains("BadOptimizations"),"explicit exclusion: "+ex.getMessage());
            return;
        }
        throw new AssertionError("Expected BadOptimizations exclusion");
    }

    static void run(Path base)throws Exception{
        for(String preset:List.of("FPS","PvP","QoL","All")){
            var entries=Resolver.inventory().stream()
                .filter(entry->preset.equals("All")||preset.equals(entry.str("category"))).toList();
            Tests.check(!entries.isEmpty()&&entries.stream().noneMatch(entry->
                Resolver.id(entry).equals(BLOCKED)||entry.str("name").equalsIgnoreCase("BadOptimizations")),
                preset+" has no blocked catalog entry");
        }
        for(String loader:List.of("fabric","forge","neoforge")){
            String game=loader.equals("neoforge")?"1.21.1":"1.20.1";
            Path root=Files.createDirectory(base.resolve("excluded-"+loader));
            Path mods=Files.createDirectory(root.resolve("mods"));
            byte[] original=jar(loader,"badoptimizations");
            Path installed=Files.write(mods.resolve("user-renamed.jar"),original);
            var timestamp=Files.getLastModifiedTime(installed);
            try(var app=new Offline(root,game,loader)){
                app.loaderVersion="47.1";app.languageVersion="47.1";
                blocked(()->app.resolve(BLOCKED,""));
                blocked(()->app.resolve("BadOptimizations","release"));
                app.aliases.put("cached-alias",BLOCKED);
                blocked(()->app.resolve("cached-alias",""));
                blocked(()->app.downloadArtifact(BLOCKED,"release",url(BLOCKED)));
                blocked(()->app.downloadArtifact(SAFE,"release",url(BLOCKED)));
                Tests.blocked(()->app.downloadArtifact(SAFE,"other",url(SAFE)),"mismatched release URL");
                Tests.blocked(()->app.downloadArtifact(SAFE,"release",
                    url(SAFE).replace("unrelated.jar","x%5c..%5coutside.jar")),"encoded path separator");
                Tests.check(app.requests==0&&app.downloads==0,"identity rejected before metadata and binary requests");

                app.cache.put(Resolver.MR+"project/"+SAFE,"{\"id\":\""+SAFE+"\"}");
                app.cache.put(Resolver.MR+"version/blocked-pin","{\"id\":\"blocked-pin\",\"project_id\":\""+BLOCKED+"\"}");
                for(String dependency:List.of(
                    "{\"dependency_type\":\"required\",\"project_id\":\""+BLOCKED+"\"}",
                    "{\"dependency_type\":\"required\",\"version_id\":\"blocked-pin\"}")){
                    app.cache.put(Resolver.MR+"project/"+SAFE+"/version","""
                        [{"id":"release","project_id":"%s","game_versions":["%s"],"loaders":["%s"],
                          "dependencies":[%s],"files":[{"filename":"candidate.jar","url":"%s","hashes":{"sha512":"%s"}}]}]
                        """.formatted(SAFE,game,loader,dependency,url(SAFE),"a".repeat(128)));
                    app.add(SAFE,"");
                    app.prepare();
                    Tests.check(app.downloads==0&&app.files.isEmpty()&&app.failed.get(SAFE).contains("BadOptimizations"),
                        loader+" direct or version-only requirement blocks parent before fetch");
                }

                var injected=new Resolver.FileSpec(BLOCKED,"release","injected.jar",url(BLOCKED),
                    Installer.digest(original,128),List.of(),List.of());
                blocked(()->app.download(injected));
                blocked(()->app.commit(injected,new HashSet<>(),new HashSet<>()));
                app.files.put(BLOCKED,injected);
                app.prepare();
                Tests.check(app.downloads==0&&app.files.isEmpty(),"injected plan is rejected before staging");

                app.payload=original;
                app.files.put(SAFE,new Resolver.FileSpec(SAFE,"release","mislabeled.jar",url(SAFE),
                    Installer.digest(original,128),List.of(),List.of()));
                app.prepare();
                app.install();
                Tests.check(app.downloads==1&&app.failed.get(SAFE).contains("BadOptimizations"),
                    "unexpected JAR identity fails verification before publication");
            }
            try(var entries=Files.list(mods)){
                Tests.check(entries.toList().equals(List.of(installed))&&Files.mismatch(installed,
                    Files.write(root.resolve("expected.jar"),original))==-1&&Files.getLastModifiedTime(installed).equals(timestamp),
                    loader+" preserves the existing renamed JAR");
            }
        }
    }
}
