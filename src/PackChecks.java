import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Run with Minecraft closed. All writes use throwaway game folders.
class PackChecks {
    static int checks;
    static void check(boolean ok)throws IOException{
        if(!ok)throw new IOException("Check failed at "+checks);
        checks++;
    }
    interface Action{void run()throws Exception;}
    static void blocked(Action a)throws Exception{
        try{a.run();}catch(IOException expected){checks++;return;}
        throw new AssertionError("Expected operation to be blocked");
    }
    static byte[] jar(String path,String data)throws IOException{
        var buf=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(buf)){
            zip.putNextEntry(new ZipEntry(path));zip.write(data.getBytes(UTF_8));
        }
        return buf.toByteArray();
    }
    static void exercise(Target t)throws Exception{
        Path game=t.root(),options=game.resolve("options.txt"),bar=game.resolve("hotbar.nbt");
        String before="version:4671\nfov:0.5\nguiScale:4\nlastServer:example.invalid\nkey_other.thing:abc\n";
        Files.writeString(options,before);
        Files.writeString(bar,"old");
        new PackPreset(t,PackPreset.Mode.OPTIONS,null).apply(s->{});
        check(Files.readString(options).equals(before.replace("0.5","1.0").replace("guiScale:4","guiScale:3")));
        check(Files.readString(bar).equals("old"));
        Files.writeString(options,before);
        new PackPreset(t,PackPreset.Mode.BAR,null).apply(s->{});
        check(Arrays.equals(Files.readAllBytes(bar),PortablePreset.bar(t.game())));
        check(Files.readString(options).equals(before));
        Files.writeString(bar,"old");
        var drift=new PackPreset(t,PackPreset.Mode.BOTH,null);
        Files.writeString(bar,"edited");
        blocked(()->drift.apply(s->{}));
        check(Files.readString(options).equals(before));
        new PackPreset(t,PackPreset.Mode.BOTH,null).apply(s->{});
        check(Files.readString(options).equals(before.replace("0.5","1.0").replace("guiScale:4","guiScale:3")));
        check(Arrays.equals(Files.readAllBytes(bar),PortablePreset.bar(t.game())));
        try(var list=Files.walk(game)){
            var backups=list.filter(p->Files.isRegularFile(p)&&!p.getParent().equals(game)).toList();
            check(backups.stream().anyMatch(p->same(p,before)));
            check(backups.stream().anyMatch(p->same(p,"edited")));
        }
        Files.writeString(options,"version:3955\nfov:0.3\n");
        blocked(()->new PackPreset(t,PackPreset.Mode.BOTH,null));
    }
    static void legacyImport(Path base)throws Exception{
        var pack=Files.createDirectory(base.resolve("upgrade"));
        Files.createDirectories(pack.resolve("minecraft/mods"));
        Files.writeString(pack.resolve("instance.cfg"),"name=Upgrade");
        Files.writeString(pack.resolve("mmc-pack.json"),"""
            {"components":[{"uid":"net.minecraft","version":"26.4.1"},{"uid":"net.fabricmc.fabric-loader","version":"0.20.1"}]}
            """);
        var target=Target.open(pack);
        var game=target.root();
        byte[] data=PortablePreset.bar(target.game());
        var bar=Files.write(game.resolve("hotbar.nbt"),data);
        String row="ABSENT  "+ManagedJars.hash(data,"SHA-512")+"  hotbar.nbt\n";
        var archive=LegacyBackupChecks.legacy(game,row);
        String original="version:5141\nchatOpacity:1.0\nimprovedTransparency:false\nother:keep\n";
        var options=Files.writeString(game.resolve("options.txt"),original);
        var both=new PackPreset(target,PackPreset.Mode.BOTH,null);
        check(both.bar==null&&!both.change.summary().isEmpty());
        both.apply(s->{});
        check(Files.readString(options).equals("version:5141\nchatOpacity:0.6\nimprovedTransparency:true\nother:keep\n"));
        check(Files.readString(archive.resolve("recovery.txt")).equals(row));
        check(Arrays.equals(Files.readAllBytes(bar),data));
        var repeat=new PackPreset(target,PackPreset.Mode.BOTH,null);
        check(repeat.bar==null&&repeat.change.summary().isEmpty());
        repeat.apply(s->{});
    }
    static boolean same(Path p,String text){
        try{return Files.size(p)==text.length()&&Files.readString(p).equals(text);}
        catch(IOException e){return false;}
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory("packs-").toRealPath();
        try{
            legacyImport(base);
            for(String loader:List.of("forge","neoforge","quilt","fabric","other")){
                var root=Files.createDirectories(base.resolve(loader));
                var uid=Target.LOADERS.entrySet().stream().filter(e->e.getValue().equals(loader))
                    .map(Map.Entry::getKey).findFirst().orElse("unknown.loader");
                Files.createDirectories(root.resolve("minecraft/mods"));
                Files.writeString(root.resolve("instance.cfg"),"name=Test");
                Files.writeString(root.resolve("mmc-pack.json"),"""
                    {"components":[{"uid":"net.minecraft","version":"1.21.11"},{"uid":"%s","version":"1.2.3"}]}
                    """.formatted(uid));
                Target t=Target.open(root);
                check(t.loader().equals(loader)&&t.canInstall()!=loader.equals("other"));
                check(t.equals(Target.open(t.root())));
                exercise(t);
            }
            var curse=Files.createDirectories(base.resolve("curse"));
            Files.writeString(curse.resolve("minecraftinstance.json"),"""
                {"gameVersion":"1.20.1","baseModLoader":{"name":"forge-47.3.0"}}
                """);
            var pack=Target.open(curse);
            check(pack.loader().equals("forge")&&pack.build().equals("47.3.0"));
            var nested=SettingsIdentity.ownership("""
                {"bundles":{"pack":{"config/fancymenu/options.txt":"a","config/other/hotbar.nbt":"b"}}}
                """);
            check(!nested.contains("options.txt")&&!nested.contains("hotbar.nbt"));
            var rootFiles=SettingsIdentity.ownership("""
                {"bundles":{"pack":{"Options.txt":"a","HOTBAR.NBT":"b"}}}
                """);
            check(rootFiles.containsAll(Set.of("options.txt","hotbar.nbt")));
            new PackPreset(pack,PackPreset.Mode.BOTH,null).apply(s->{});
            Hotbar.verify(Files.readAllBytes(curse.resolve("hotbar.nbt")),"1.20.1");
            check(new PackPreset(pack,PackPreset.Mode.BOTH,null).bar==null);
            check(Files.readString(curse.resolve("options.txt")).startsWith("version:3465"));
            // A renamed export must not silently resolve to a sibling hotbar.nbt.
            Path custom=base.resolve("custom.nbt");
            Files.write(base.resolve("hotbar.nbt"),PortablePreset.bar("1.21.11"));
            Files.writeString(custom,"broken");
            blocked(()->InstallPreset.readBar(custom,"1.21.11"));
            Files.write(custom,PortablePreset.bar("1.21.11"));
            blocked(()->InstallPreset.readBar(custom,"1.20.1"));
            check(Arrays.equals(InstallPreset.readBar(custom,"1.21.11"),PortablePreset.bar("1.21.11")));
            String toml="""
                modLoader="javafml"
                loaderVersion="[47,)"
                [[mods]]
                modId="example"
                version="1.0"
                [[dependencies.example]]
                modId="minecraft"
                versionRange="[1.20,1.21)"
                mandatory=true
                """;
            var forge=jar("META-INF/mods.toml",toml);
            var neo=jar("META-INF/neoforge.mods.toml",toml);
            var rule=LoaderManifest.inspect(forge,"forge").meta().get("depends").get("minecraft");
            check(Versions.accepts(rule,"1.20.1")&&!Versions.accepts(rule,"1.21"));
            check(LoaderManifest.inspect(neo,"neoforge").ids().contains("example"));
            blocked(()->LoaderManifest.inspect(forge,"neoforge"));
            blocked(()->LoaderManifest.inspect(neo,"forge"));
            blocked(()->LoaderManifest.inspect(forge,"quilt"));
            blocked(()->LoaderManifest.inspect(jar("META-INF/mods.toml",toml+toml),"forge"));
            var quilt=jar("quilt.mod.json","{\"quilt_loader\":{\"id\":\"example\",\"version\":\"1.0\"}}");
            check(LoaderManifest.inspect(quilt,"quilt").ids().contains("example"));
            System.out.println("Pack checks passed "+checks);
        }finally{
            try(var paths=Files.walk(base)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }
}
