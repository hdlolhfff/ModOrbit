import java.io.*;
import java.nio.file.*;
import java.util.*;

// Synthetic regression inputs, independent of launcher discovery and real profiles.
final class SettingsFixtures {
    static void expect(boolean condition,String name){
        if(!condition)throw new AssertionError(name);
    }
    static final String C="config/continuity.json",S="config/sodium-extra-options.json";
    static final String SOURCE="""
        version:5141
        renderDistance:18
        simulationDistance:12
        mipmapLevels:3
        soundCategory_music:0.25
        key_key.forward:key.keyboard.e
        key_key.jump:key.keyboard.g
        resourcePacks:["never-transfer"]
        soundDevice:never-transfer
        lastServer:never-transfer
        token:never-transfer
        """;
    static final String DEST="""
        version:4671
        renderDistance:8
        renderDistance:8
        simulationDistance:5
        mipmapLevels:0
        soundCategory_music:1.0
        key_key.forward:key.keyboard.w
        key_key.jump:key.keyboard.space
        key_other.action:key.keyboard.g
        soundDevice:local
        resourcePacks:[]
        lastServer:local
        token:local
        unknown:target:only
        """.replace("\n","\r\n");
    static SettingsRules.Profile source(){
        return new SettingsRules.Profile("26.4.1",Map.of("continuity","3.0.1","sodium-extra","0.9.10+mc26.4.1"),
            Map.of("options.txt",SOURCE,C,"{\"connected_textures\":true,\"unknown\":\"never-transfer\"}",
                S,"{\"extra_settings\":{\"show_fps\":true,\"reduce_resolution_on_mac\":true}}"));
    }
    static SettingsRules.Report report(String options,String continuity,Set<String> owned){
        var dest=new SettingsRules.Profile("1.21.11",Map.of("continuity","3.0.1-beta.1","sodium-extra","0.9.6+mc1.21.11"),
            Map.of("options.txt",options,C,continuity,S,"{\"extra_settings\":{\"show_fps\":false,\"reduce_resolution_on_mac\":false}}"));
        return new SettingsRules(source(),dest,owned).plan();
    }
    static void preferences(){
        String json="{ \"custom_block_layers\":false, \"connected_textures\":false, \"extra\":[1.00,null,\"a:b\"] }";
        var good=report(DEST,json,Set.of());
        expect(good.edits().get("options.txt").equals(DEST.replace("renderDistance:8","renderDistance:18")
            .replace("simulationDistance:5","simulationDistance:12").replace("mipmapLevels:0","mipmapLevels:3")
            .replace("music:1.0","music:0.25").replace("keyboard.w","keyboard.e")),"CRLF, duplicate and collision");
        expect(good.edits().get(C).equals(json.replace("textures\":false","textures\":true")),"lossless JSON");
        expect(good.edits().get(S).equals("{\"extra_settings\":{\"show_fps\":true,\"reduce_resolution_on_mac\":false}}"),"device field");
        expect(!good.rows().toString().contains("never-transfer")&&!good.edits().toString().contains("never-transfer"),"no private source values in preview or output");
        expect(good.rows().stream().anyMatch(s->s.contains("CONFLICT")&&s.contains("jump")),"occupied binding");
        expect(!report(DEST,json,Set.of(C)).edits().containsKey(C),"managed override");
        expect(report(DEST+"renderDistance:9",json,Set.of()).edits().isEmpty(),"inconsistent duplicates");
        expect(report(DEST.replace("4671","5141"),json,Set.of()).edits().isEmpty(),"version mismatch");
        for(String bad:List.of("{\"connected_textures\":\"false\"}","{\"connected_textures\":false,}",
                "{\"connected_textures\":true,\"connected_textures\":false}","{\"connected_textures\":false} more"))
            expect(!report(DEST,bad,Set.of()).edits().containsKey(C),"invalid schema");
        var empty=new SettingsRules.Profile("1.20.1",Map.of(),Map.of());
        expect(new SettingsRules(source(),empty,Set.of()).plan().edits().isEmpty(),"no baseline");
        var legacy=new SettingsRules.Profile("1.20.1",Map.of("continuity","3.0.1-beta.1"),
            Map.of("options.txt",DEST.replace("4671","3465"),C,json));
        var down=new SettingsRules(source(),legacy,Set.of()).plan();
        expect(down.edits().keySet().equals(Set.of("options.txt")),"unreviewed release on older game");
        expect(down.edits().get("options.txt").startsWith("version:3465"),"keep destination version");
        var mods=Map.of("oneconfig","1.13.0");
        var from=new SettingsRules.Profile("26.4.1",mods,Map.of("options.txt",SOURCE,
            SettingsRules.KEYS,"{\"controls\":{\"key.forward\":\"key.keyboard.e\"}}"));
        var to=new SettingsRules.Profile("1.21.11",mods,Map.of("options.txt",DEST,
            SettingsRules.KEYS,"{\"controls\":{\"key.forward\":\"key.keyboard.w\"}}"));
        var invalidMirror=new SettingsRules.Profile("1.21.11",mods,Map.of("options.txt",DEST,
            SettingsRules.KEYS,"{\"controls\":[\"key.keyboard.e\"]}"));
        expect(!new SettingsRules(from,invalidMirror,Set.of()).plan().edits().containsKey(SettingsRules.KEYS),
            "array is not a binding object");
        var both=new SettingsRules(from,to,Set.of()).plan();
        expect(both.edits().get(SettingsRules.KEYS).equals(from.files().get(SettingsRules.KEYS)),"mirror sync");
        expect(!new SettingsRules(from,to,Set.of(SettingsRules.KEYS)).plan().edits().get("options.txt")
            .contains("key.keyboard.e"),"protected mirror blocks associated binding");
    }
    static void rejected(SettingsCopy.Guard job){
        try{job.check();throw new AssertionError("expected refusal");}
        catch(IOException expected){}
    }
    static Target cluster(Path data,String id,boolean shared,String issue){
        Path root=data.resolve("clusters").resolve("folder"+id);
        return new Target(root,"same name",shared?"26.4.1":"1.21.11","fabric","0.16.14","25",
            root.resolve("mods"),shared?null:root,data,id,"",issue);
    }
    static void identities()throws IOException{
        Path data=Path.of("synthetic").toAbsolutePath().normalize();
        Target a=cluster(data,"1",true,""),b=cluster(data,"2",false,"");
        SettingsCopy.validateSelection(a,List.of(b));
        expect(!SettingsIdentity.label(a).equals(SettingsIdentity.label(b)),"duplicate display names");
        rejected(()->SettingsCopy.validateSelection(null,List.of(b)));
        var wrong=new Target(a.root(),a.name(),"1.21.11",a.loader(),a.build(),a.javaVersion(),a.mods(),null,
            data,a.clusterId(),"","");
        rejected(()->SettingsCopy.validateSelection(wrong,List.of(b)));
        rejected(()->SettingsCopy.validateSelection(b,List.of(a)));
        rejected(()->SettingsCopy.validateSelection(a,List.of(b,b)));
        rejected(()->SettingsCopy.validateSelection(a,List.of(cluster(data,"2",false,"not ready"))));
        rejected(()->SettingsCopy.validateSelection(a,List.of(cluster(data.resolve("other"),"2",false,""))));
        rejected(()->SettingsIdentity.unique(a,List.of(a,a)));
        rejected(()->SettingsIdentity.unique(a,List.of(b)));
        expect(SettingsIdentity.shared(data,null).equals(data.resolve(".minecraft")),"default shared");
        expect(SettingsIdentity.shared(data,"group").equals(data.resolve("shared/group")),"named shared");
        for(String name:List.of("","..","x/y","x\\y","name\n"," .","a:b"))
            rejected(()->SettingsIdentity.shared(data,name));
        expect(SettingsIdentity.ownership("{\"bundles\":{\"p\":{\"Config/Continuity.json\":{}}}}")
            .equals(Set.of(C)),"case-insensitive ownership");
        for(String lock:List.of("{}","{\"bundles\":null}","{\"bundles\":{},\"bundles\":{}}",
            "{\"bundles\":{\"p\":{\"config/./continuity.json\":1}}}","{\"bundles\":{\"p\":[]}}"))
            rejected(()->SettingsIdentity.ownership(lock));
        expect(SettingsIdentity.gameProcess("/other/binary",new String[]{"--gameDir=example"})&&
            SettingsIdentity.gameProcess("/bin/java",new String[]{"@arguments"}),"process variants");
    }
    static void coverage(){
        var b=new SettingsRules.Profile("1.21.11",Map.of("continuity","3.0.1-beta.1"),
            Map.of("options.txt",DEST,C,"{\"connected_textures\":false,\"unknown\":[],\"other\":{}}"));
        var sound=new SettingsRules.Profile("26.4.1",Map.of(),Map.of("options.txt",
            "version:5141\nsoundCategory_master:0.5\nsoundCategory_ui:0.3\n"));
        var older=new SettingsRules.Profile("1.20.1",Map.of(),Map.of("options.txt",
            "version:3465\nsoundCategory_master:0.8\nsoundCategory_ui:1.0\n"));
        expect(new SettingsRules(sound,older,Set.of()).plan().edits().get("options.txt")
            .equals("version:3465\nsoundCategory_master:0.5\nsoundCategory_ui:1.0\n"),"common and unverified sound fields");
        var variant=new SettingsRules.Profile("26.4.1",Map.of("continuity","3.0.1+26.3"),source().files());
        var plan=new SettingsRules(variant,b,Set.of()).plan();
        expect(!plan.edits().containsKey(C),"unknown build suffix");
        expect(plan.rows().stream().filter(r->r.contains("empty container")).count()==2,"empty containers");
        var blocked=new SettingsRules(source(),b,Set.of("options.txt")).plan();
        expect(blocked.edits().isEmpty()&&blocked.rows().stream().anyMatch(r->r.contains(C)&&r.contains("@")),
            "field inventory even if options blocked");
        var left=new SettingsRules.Profile("26.4.1",Map.of(),Map.of("options.txt",
            "version:5141\nkey_key.forward:key.keyboard.e\nkey_key.back:key.keyboard.r\nprivate-field:secret\n"));
        var right=new SettingsRules.Profile("1.21.11",Map.of(),Map.of("options.txt",
            "version:4671\nkey_key.forward:key.keyboard.w\nkey_key.back:key.keyboard.e\nkey_other:key.keyboard.r\n"));
        var chain=new SettingsRules(left,right,Set.of()).plan();
        expect(chain.edits().isEmpty()&&chain.rows().stream().filter(r->r.contains("binding already occupied")).count()==2,
            "collision after rejected move");
        expect(!chain.rows().toString().contains("private-field")&&!chain.rows().toString().contains("secret"),
            "unknown key and value redacted");
        var mirror=new SettingsRules.Profile("1.21.11",Map.of("oneconfig","1.13.0"),
            Map.of("options.txt",DEST,SettingsRules.KEYS,
            "{\"controls\":{\"key.forward\":\"key.keyboard.w\",\"other\":\"key.keyboard.e\"}}"));
        expect(!new SettingsRules(source(),mirror,Set.of()).plan().edits().containsKey(SettingsRules.KEYS),
            "mirror-only occupancy");
    }
    record Snapshot(String identity,SettingsRules.Profile profile,SettingsCopy.Guard guard) implements SettingsCopy.Snapshot{
        public Set<String> protectedFiles(){return Set.of();}
        public List<String> exclusions(){return List.of("UNSUPPORTED  config/example");}
        public void verify()throws IOException{guard.check();}
    }
    // The caller supplies the test runner's private disposable scratch root.
    static void paths(Path scratch)throws IOException{
        if(!System.getProperty("os.name").startsWith("Mac")||!"aarch64".equals(System.getProperty("os.arch")))return;
        Path root=Files.createTempDirectory(scratch,"settings-");
        Path file=Files.writeString(root.resolve("options.txt"),DEST);
        Path other=Files.writeString(root.resolve("unrelated"),"untouched");
        try(var dir=new PinnedDirectory(root)){
            var before=dir.find("options.txt");
            Files.createSymbolicLink(root.resolve("redirect"),other);
            rejected(()->dir.read("redirect",dir.find("redirect"),8192));
            rejected(()->dir.find("../unrelated"));
            Files.createLink(root.resolve("duplicate"),file);
            rejected(()->SettingsInventory.regular("options.txt",dir.find("options.txt")));
            Files.delete(root.resolve("duplicate"));
            var fresh=dir.find("options.txt");
            rejected(()->dir.read("options.txt",fresh,8192,()->{
                Files.move(file,root.resolve("preserved"));
                Files.createSymbolicLink(file,other);
            }));
            rejected(()->dir.require("options.txt",before));
            expect(Files.readString(other).equals("untouched")&&Files.readString(root.resolve("preserved")).equals(DEST),
                "descriptor race preserves both versions");
        }
    }
    static void run()throws IOException{
        preferences();
        identities();
        coverage();
        var first=new Snapshot("A",source(),()->{});
        var second=new Snapshot("B",source(),()->{});
        var stale=new Snapshot("C",source(),()->{throw SettingsInventory.drift();});
        rejected(()->SettingsCopy.compare(List.of(first,second,stale),()->{}));
        rejected(()->SettingsCopy.compare(List.of(first,second),()->{throw new InterruptedIOException();}));

        hardenedPreview();
    }
    private static void hardenedPreview()throws IOException{
        var shared=new SettingsRules.Profile("26.4.1",source().mods(),source().files(),true);
        var dest=new SettingsRules.Profile("1.21.11",Map.of("continuity","3.0.1-beta.1"),
            Map.of("options.txt",DEST,C,"{\"connected_textures\":false}"));
        var plan=new SettingsRules(shared,dest,Set.of()).plan();
        expect(!plan.edits().containsKey(C)&&plan.edits().get("options.txt").contains("key_key.forward:key.keyboard.w"),
            "shared author unknown even with matching JARs");
        var folded=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        folded.add("Example.jar");
        rejected(()->ManagedJars.exactNames(Set.of("example.jar"),folded));
        ManagedJars.exactNames(Set.of("Example.jar"),folded);
        var t=cluster(Path.of("synthetic").toAbsolutePath().normalize(),"2",false,"");
        var row=List.of("2",t.name(),"folder2",t.game(),"4",t.build(),"3","","","","","");
        Json global=new Json(null);
        SettingsIdentity.registration(t,List.of(row),global);
        rejected(()->SettingsIdentity.registration(t,List.of(row,row),global));
        var override=new ArrayList<>(row);
        override.set(8,"--gameDir=elsewhere");
        rejected(()->SettingsIdentity.registration(t,List.of(override),global));
        var alias=new ArrayList<>(row);
        alias.set(2,"FOLDER2");
        rejected(()->SettingsIdentity.registration(t,List.of(alias),global));
        int[] calls={0};
        var first=new Snapshot("first",source(),()->{
            if(++calls[0]>1)throw SettingsInventory.drift();
        });
        rejected(()->SettingsCopy.compare(List.of(first,new Snapshot("second",dest,()->{})),()->{}));
        expect(calls[0]==2,"reverse sweep finds late source drift");
        expect(SettingsIdentity.gameProcess("/bin/minecraft-wrapper",new String[]{"opaque"}),"wrapper process");

    }
}
