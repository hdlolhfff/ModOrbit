import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.swing.*;

// Real Swing Preview and Install actions, with a fixture feed and a synthetic filesystem.
class DefaultsGuiTest {
    static class OfflineApp extends ModOrbit {
        OfflineApp()throws Exception{super();}
        @Override boolean yes(String message){return true;}
        @Override void error(Exception error){throw new AssertionError(error);}

        @Override Installer newInstaller(Selection selection)throws IOException{
            return new Installer(selection.target().mods().getParent(),selection.game(),selection.loader(),this::log){
                final byte[] fixture=switch(loader){
                    case "fabric" -> Tests.jar("fixturemod","");
                    case "forge" -> LoaderTests.jar("forge","fixturemod","[1,)","");
                    case "neoforge" -> LoaderTests.jar("neoforge","fixturemod","[1,)","");
                    default -> throw new IOException("Unexpected fixture loader");
                };
                boolean offered;

                @Override void verifyGame(){}
                @Override FileSpec resolve(String id,String pin)throws IOException{
                    if(offered)throw skip("Other projects are unavailable in this offline fixture");
                    offered=true;
                    try{return new FileSpec(id,"fixture","preset-mod.jar","",digest(fixture,128),List.of(),List.of());}
                    catch(Exception e){throw new IOException(e);}
                }
                @Override byte[] download(FileSpec file){return fixture;}
            };
        }
    }

    static void idle(OfflineApp app)throws Exception{
        long deadline=System.nanoTime()+30_000_000_000L;
        boolean[] busy={true};
        while(busy[0]&&System.nanoTime()<deadline){
            Thread.sleep(25);
            SwingUtilities.invokeAndWait(()->busy[0]=app.busy);
        }
        if(busy[0])throw new AssertionError("Preview or install did not finish");
    }

    static byte[] expected(String name)throws IOException{
        try(var in=GameDefaults.class.getResourceAsStream("/game-defaults/"+name)){
            if(in==null)throw new IOException("Test requires packaged defaults");
            return in.readAllBytes();
        }
    }

    static void exercise(Target target,int group,boolean optionsCompatible)throws Exception{
        Path game=target.gameRoot(),mods=target.mods();
        Tests.check(game!=null&&mods!=null&&!game.equals(mods),"verified game and mods destinations "+target);
        Files.createDirectories(game);
        Files.writeString(game.resolve("hotbar.nbt"),"original hotbar");
        Files.writeString(game.resolve("options.txt"),"original options");
        Files.writeString(game.resolve("keep.txt"),"unrelated");
        OfflineApp[] holder=new OfflineApp[1];
        try{
            SwingUtilities.invokeAndWait(()->{
                try{
                    var app=new OfflineApp();
                    holder[0]=app;
                    app.targets.addItem(target);
                    app.targets.setSelectedItem(target);
                    app.groups.get(group).doClick();
                    app.preview.doClick();
                }catch(Exception ex){throw new AssertionError(ex);}
            });
            OfflineApp app=holder[0];
            idle(app);
            SwingUtilities.invokeAndWait(()->{
                String out=app.output.getText();
                Tests.check(out.contains("READY  "+game.resolve("hotbar.nbt"))&&app.install.isEnabled(),"hotbar preview: "+out);
                if(optionsCompatible)
                    Tests.check(out.contains("READY  "+game.resolve("options.txt")),"compatible options preview: "+out);
                else
                    Tests.check(out.contains("WARNING  hotbar.nbt")&&out.contains("may not work in "+target.game())&&
                        out.contains("SKIP  "+game.resolve("options.txt")),"older hotbar warning and options skip: "+out);
            });
            Tests.check(Files.readString(game.resolve("options.txt")).equals("original options")&&
                Files.readString(game.resolve("hotbar.nbt")).equals("original hotbar"),"preview preserves originals for preset "+group);
            SwingUtilities.invokeAndWait(()->app.install.doClick());
            idle(app);
            Tests.check(Files.isRegularFile(mods.resolve("preset-mod.jar")),"preset installed matching "+target.loader()+" JAR");
            Tests.check(!Files.exists(mods.resolve("options.txt"))&&!Files.exists(mods.resolve("hotbar.nbt"))&&
                Files.readString(game.resolve("keep.txt")).equals("unrelated"),"no settings in mods or unrelated edits");
            Tests.check(Arrays.equals(Files.readAllBytes(game.resolve("hotbar.nbt")),expected("hotbar.nbt")),
                "preset "+group+" installed exact bundled hotbar");
            try(var entries=Files.list(game)){
                var backup=entries.filter(p->p.getFileName().toString().startsWith("modorbit-settings-backup-")).findFirst().orElseThrow();
                Tests.check(Files.readString(backup.resolve("originals/hotbar.nbt")).equals("original hotbar"),"original hotbar backed up");
                if(optionsCompatible){
                    Tests.check(Arrays.equals(Files.readAllBytes(game.resolve("options.txt")),expected("options.txt")),
                        "preset "+group+" installed exact bundled options");
                    Tests.check(Files.readString(backup.resolve("originals/options.txt")).equals("original options"),"original options backed up");
                }else{
                    Tests.check(Files.readString(game.resolve("options.txt")).equals("original options")&&
                        Files.notExists(backup.resolve("originals/options.txt")),"older release retains original options");
                }
            }
        }finally{
            SwingUtilities.invokeAndWait(()->{if(holder[0]!=null){holder[0].discard();holder[0].dispose();}});
        }
    }

    static Path prism(Path base,String name,String game,String uid,String build,String extra)throws IOException{
        Path root=Files.createDirectories(base.resolve(name));
        Files.createDirectory(root.resolve("minecraft"));
        Files.writeString(root.resolve("instance.cfg"),"name="+name+"\nJavaVersion=21\n");
        Files.writeString(root.resolve("mmc-pack.json"),"""
            {"components":[
              {"uid":"net.minecraft","version":"%s"},
              {"uid":"%s","version":"%s","cachedRequires":[{"uid":"net.minecraft","equals":"%s"}]}
            ]}
            """.formatted(game,uid,build,game));
        if(!extra.isBlank())Files.writeString(Files.createDirectory(root.resolve("patches")).resolve(uid+".json"),extra);
        return root;
    }

    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory("orbit-settings-gui-");
        try{
            String neo="""
                {"uid":"net.neoforged","version":"21.11.1","libraries":[{"name":"net.neoforged.fancymodloader:loader:4.0.45@jar"}]}
                """;
            exercise(Target.open(prism(base,"Fabric-FPS","1.21.11","net.fabricmc.fabric-loader","0.20.1","")),0,true);
            exercise(Target.open(prism(base,"Forge-PvP","1.21.11","net.minecraftforge","61.0.1","")),1,true);
            exercise(Target.open(prism(base,"NeoForge-QoL","1.21.11","net.neoforged","21.11.1",neo)),2,true);
            for(int group=0;group<4;group++)
                exercise(Target.open(prism(base,"Older-Fabric-"+group,"1.20.1","net.fabricmc.fabric-loader","0.16.14","")),group,false);
            for(String path:args){
                Path folder=Path.of(path);
                if(!Files.isRegularFile(folder.resolve(".modorbit-test-fixture")))
                    throw new IOException("Use only disposable fixture clusters.");
                Target target=Target.open(folder);
                exercise(target,3,!target.game().equals("1.20.1"));
            }
            Path noNeo=prism(base,"Unsupported-NeoForge","1.16.5","net.neoforged","21.11.1","");
            Tests.blocked(()->Target.open(noNeo),"unsupported NeoForge game cannot become a target");
            System.out.println("PASS four presets, loader filtering, exact hotbars, backups, and older options preservation");
        }finally{
            try(var paths=Files.walk(base)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
}
