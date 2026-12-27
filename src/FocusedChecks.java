import java.nio.file.*;
import java.util.*;
import java.io.*;
final class FocusedChecks {
    static void hold(Path base)throws Exception{
        var resolver=new Resolver("1.20.1","fabric");
        Tests.check(Resolver.selection(List.of("All","FPS")).size()==168&&Resolver.inventory().size()==166,"All");
        Tests.check(resolver.discoveryCatalog().stream().map(Resolver::id).toList().containsAll(Resolver.GROUP.keySet()),"provider discovery");
        Tests.blocked(()->resolver.guardMod(Installer.inspect(Tests.jar("parent","",Tests.jar("safe",""),
            Tests.versionedJar("favorita","0.5.1+mc1.20.1","")))),"second child");
        Tests.blocked(()->Installer.inspect(Tests.jar("bad",",\"provides\":[42]")),"typed alias");
        var own=new UpdateOwnership("",false,Map.of("managed.jar",new UpdateOwnership.Link("a".repeat(40),"","project",true,false)),Map.of(),Map.of(),List.of());
        Tests.blocked(()->own.checkObserved("managed.jar","b".repeat(40)),"ownership mismatch");
        for(boolean reverse:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("hold-"+reverse));
            byte[] bridge=Tests.jar("bridge","");
            Files.write(target.mods().resolve("old.jar"),bridge);
            try(var pages=new UpdateTests.Pages(target);var plan=new Installer(target.mods().getParent(),"1.20.1","fabric",s->{}){
                List<Json> discoveryCatalog(){return pages.catalog;}
                String read(String url)throws IOException{return pages.read(url);}
                byte[] transfer(String url)throws IOException{return pages.download(url);}
            }){
                String a=Tests.requires(Resolver.MOUSE,""),b=Tests.requires(Resolver.FAVORITA,Resolver.HELD);
                String deps=(reverse?b:a).replace("]","")+","+(reverse?a:b).substring(1);
                pages.page("BRIDGE01",pages.row("BRIDGE01","old",bridge,deps));
                for(String id:List.of("MaDESStl","SAFE0001","CALLER01",Resolver.FAVORITA)){
                    String v=id.equals(Resolver.FAVORITA)?Resolver.HELD:id;
                    pages.page(id,pages.row(id,v,Tests.jar(id.toLowerCase(Locale.ROOT),""),
                        id.equals("CALLER01")?Tests.requires("BRIDGE01",""):"[]").replace("\"1.20\"","\"1.20.1\""));
                    plan.add(id,"");
                }
                plan.prepare();
                Tests.check(plan.files.keySet().equals(Set.of("SAFE0001"))&&
                    pages.requested.equals(List.of(Tests.artifact("SAFE0001","SAFE0001"))),"scoped hold "+plan.failed+" "+pages.requested);
                plan.install();
                Tests.check(Arrays.equals(bridge,Files.readAllBytes(target.mods().resolve("old.jar"))),"preserved");
            }
        }
    }
    static void survivingPins(Path base)throws Exception{
        for(boolean reverse:List.of(false,true))for(boolean indirect:List.of(false,true))for(boolean exact:List.of(false,true)){
            var target=UpdateTests.target(base.resolve("replay-"+reverse+"-"+indirect+"-"+exact));
            try(var pages=new UpdateTests.Pages(target);var plan=new Tests.SelectionPreview(target,pages)){
                var latest=Tests.versionedJar("library","2","");
                pages.page("LIBRARY1",pages.row("LIBRARY1","old",Tests.jar("library",""),"[]"),
                    pages.row("LIBRARY1","new",latest,"[]"));
                pages.page("AAA00001",pages.row("AAA00001","bad",Tests.jar("bad","",Tests.jar("bbe","")),
                    Tests.requires("LIBRARY1","old")));
                pages.page("PARENT01",pages.row("PARENT01","parent",Tests.jar("parent",""),Tests.requires("LIBRARY1",exact?"new":"")));
                String survivor=indirect?"PARENT01":"LIBRARY1";
                plan.add(reverse?survivor:"AAA00001",reverse&&exact&&!indirect?"new":"");
                plan.add(reverse?"AAA00001":survivor,!reverse&&exact&&!indirect?"new":"");
                plan.prepare();
                Tests.check(plan.files.containsKey(survivor)&&plan.files.get("LIBRARY1").version().equals("new")&&
                    !plan.files.containsKey("AAA00001"),"orphan pin "+plan.failed);
                plan.install();
                Tests.check(Arrays.equals(latest,Files.readAllBytes(target.mods().resolve("new.jar")))&&
                    Files.notExists(target.mods().resolve("old.jar")),"only surviving bytes");
            }
        }
        var sample=Files.write(base.resolve("sample.nbt"),Tests.nbt(4671));
        var root=Files.createDirectory(base.resolve("hotbar"));
        Installer.hotbar(sample,root,"1.21.11");
        Tests.check(Files.mismatch(sample,root.resolve("hotbar.nbt"))==-1,"hotbar");
        Files.write(root.resolve("hotbar.nbt"),Tests.nbt(123));
        Installer.hotbar(sample,root,"1.21.11");
        Tests.check(Arrays.equals(Tests.nbt(123),Files.readAllBytes(root.resolve("hotbar.nbt"))),"preserve hotbar");
    }
    public static void main(String[] args)throws Exception{
        if(args.length>1){
            int failures=0;
            for(String arg:args)try{main(new String[]{arg});}
            catch(Throwable failure){System.out.println("FAIL "+arg);failure.printStackTrace();failures++;}
            if(failures>0)throw new AssertionError(failures+" focused groups failed");
            return;
        }
        Tests.checks=0;
        var base=Files.createTempDirectory(Path.of("data").toAbsolutePath(),args[0]);
        switch(args[0]){
            case "hold" -> hold(base);
            case "replay" -> survivingPins(base);
            case "repair" -> Tests.repairRegressions(base);
            case "exclusions" -> Tests.blockedDownloads(base);
            case "ownership" -> OneClientTests.run(base);
            case "updates" -> {UpdateTests.productionUpdates(base);UpdateTests.discoveryFailures(base);UpdateTests.remoteLink(base);UpdateTests.privateSources(base);}
            case "editor" -> SettingsWriteChecks.editor(base);
            case "settings" -> {SettingsFixtures.paths(base);SettingsWriteChecks.main(args);}
            default -> throw new AssertionError();
        }
        System.out.println("PASS "+args[0]+" counted assertions "+Tests.checks);
    }
}
