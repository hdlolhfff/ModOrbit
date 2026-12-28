import java.nio.file.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;

final class PortableChecks {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        for(var game:List.of("1.16","1.19.4","1.20.1","1.21.1","1.21.11","26.4.1")){
            var doc=PreferenceDocument.options(new String(PortablePreset.options(game),StandardCharsets.UTF_8));
            check(doc.values.get("version").equals(Integer.toString(PresetVersions.id(game))),"wrong version");
            check(doc.values.get("renderDistance").equals("24")&&doc.values.get("fov").equals("1.0"),"settings");
            check("3".equals(doc.values.get("guiScale")),"GUI scale for "+game);
            check(doc.values.containsKey("simulationDistance")== (PresetVersions.id(game)>=2860),"simulation distance");
            check(!doc.values.containsKey("lastServer")&&!doc.values.containsKey("resourcePacks"),"personal data");
        }
        check(!PortablePreset.hasBar("1.15.2"),"unsupported release");
        try{PortablePreset.bar("1.15.2");throw new AssertionError("wrong hotbar");}catch(IOException expected){}
        if(PortablePreset.hasBar("1.21.11")){
            for(String game:List.of("1.16","1.20.1","1.20.4","1.20.5","1.21.1","1.21.4","1.21.5","1.21.10")){
                var data=PortablePreset.bar(game);
                Hotbar.verify(data,game);
                data[0]=0;
                check(PortablePreset.bar(game)[0]==10,"preset cache isolation");
            }
            check(Arrays.equals(PortablePreset.bar("1.21.11"),PortablePreset.bar("26.4.1")),"future migration");
        }
        if(args.length==0){System.out.println("PASS built-in options and hotbar gating");return;}
        var root=Path.of(args[0]).toRealPath();
        if(!Files.isRegularFile(root.resolve(".modorbit-test-fixture"))||Files.exists(root.resolve("options.txt"))
            ||Files.exists(root.resolve("hotbar.nbt")))throw new AssertionError("Expected blank disposable fixture");
        var t=Target.open(root);
        check(t.game().equals("1.21.11")&&PresetVersions.destination(t)&&t.oneClientData()!=null,"fixture target "+t.issue());
        var first=InstallPreset.preview(t,System.out::println);
        System.out.println(first.details());
        check(first.seed()&&first.source()==null&&first.digest()!=null,"no built-in preset");
        first.apply(t,System.out::println);
        var bar=root.resolve("hotbar.nbt");
        var options=root.resolve("options.txt");
        check(Arrays.equals(Files.readAllBytes(bar),PortablePreset.bar(t.game())),"hotbar");
        check(Arrays.equals(Files.readAllBytes(options),PortablePreset.options(t.game())),"seed");
        var second=InstallPreset.preview(t,System.out::println);
        check(!second.seed()&&second.digest()==null,"repeat should keep existing files");
        Files.writeString(options,"version:4671\nfov:0.5\nlastServer:example.invalid\n");
        Files.writeString(bar,"old bar");
        var third=InstallPreset.preview(t,System.out::println);
        third.apply(t,System.out::println);
        check(Files.readString(options).equals("version:4671\nfov:1.0\nlastServer:example.invalid\n"),"merge");
        try(var backups=Files.newDirectoryStream(root,"modorbit-hotbar-backup-*")){
            check(Files.readString(backups.iterator().next().resolve("hotbar.nbt")).equals("old bar"),"backup");
        }
        check(Arrays.equals(Files.readAllBytes(bar),PortablePreset.bar(t.game())),"replacement");
        System.out.println("PASS clean install, repeat, settings merge and hotbar backup");
    }
}
