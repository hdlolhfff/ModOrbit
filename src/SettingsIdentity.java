import java.util.*;
import java.nio.file.*;
import java.io.*;

final class SettingsIdentity {
    static String display(String name){
        var out=new StringBuilder();
        name.codePoints().forEach(c->{
            if(c<32||c>=127||c=='\\')out.append("\\u{").append(Integer.toHexString(c)).append("}");
            else out.appendCodePoint(c);
        });
        return out.toString();
    }
    static String label(Target t){
        return (t.hotbarRoot()==null?"Shared":"Dedicated")+" #"+t.clusterId()+"  "+t.game()+
            "  "+t.loaderLabel()+" "+t.build()+"  "+display(t.root().toString());
    }
    static void eligible(Target t)throws IOException{eligible(t,false);}
    static void eligible(Target t,boolean pack)throws IOException{
        if(t==null||t.oneClientData()==null||t.root()==null||!t.root().isAbsolute()||
           !t.root().equals(t.root().normalize())||t.hotbarRoot()!=null&&!t.root().equals(t.hotbarRoot())||
           !t.oneClientData().resolve(OneClient.CLUSTERS).equals(t.root().getParent())||
           !t.root().resolve("mods").equals(t.mods())||!t.issue().isBlank()||
           (pack?!t.nonFabric():!"fabric".equals(t.loader())||!t.installIssue().isBlank()||!Target.validBuild(t.build()))||
           !t.clusterId().matches("[1-9][0-9]*")||!Target.isSupportedGame(t.game()))
            throw new IOException(pack?"Choose a ready, registered OneClient instance.":"Choose a ready, registered Fabric cluster with a pinned build");
    }
    static void unique(Target t,List<Target> registered)throws IOException{
        eligible(t);
        var matches=registered.stream().filter(r->r.root().equals(t.root())||
                r.clusterId().equals(t.clusterId())).toList();
        if(!matches.equals(List.of(t)))throw SettingsInventory.drift();
    }
    static Path shared(Path data,String group)throws IOException{
        if(group==null)return data.resolve(".minecraft");
        if(group.isBlank()||!group.equals(group.strip())||group.equals(".")||group.equals("..")||
           group.contains("/")||group.contains("\\")||group.contains(":")||
           group.chars().anyMatch(Character::isISOControl))throw new IOException("Ambiguous shared group");
        return data.resolve("shared").resolve(group);
    }
    static Set<String> ownership(String text)throws IOException{
        try{
            Json lock=Json.parse(text,true);
            if(!lock.keys().equals(Set.of("bundles"))||!(lock.get("bundles").value() instanceof Map))
                throw new IllegalArgumentException();
            var result=new TreeSet<String>();
            var bundles=lock.get("bundles");
            for(String owner:bundles.keys()){
                var entries=bundles.get(owner);
                if(owner.isBlank()||!(entries.value() instanceof Map))throw new IllegalArgumentException();
                for(String file:entries.keys()){
                    String normal=file.replace('\\','/').toLowerCase(Locale.ROOT);
                    if(normal.contains(":")||normal.chars().anyMatch(Character::isISOControl))
                        throw new IllegalArgumentException();
                    for(String part:normal.split("/",-1))
                        if(part.isBlank()||part.equals(".")||part.equals("..")||!part.equals(part.strip()))
                            throw new IllegalArgumentException();
                    for(var group:List.of(PresetFiles.CONFIG,PresetFiles.POLY))for(String fileName:group){
                        if(normal.equals("config")||normal.equals("profiles")||normal.startsWith("profiles/")||
                            normal.endsWith("/"+fileName)||normal.equals(fileName))result.add("config/"+fileName);
                    }
                    // Bundle paths are relative to this game directory. A mod's
                    // config/fancymenu/options.txt is a different file.
                    if(normal.equals("hotbar.nbt")||normal.equals(SettingsRules.OPTIONS))result.add(normal);
                    for(String path:SettingsRules.files()){
                        if(path.equals(SettingsRules.OPTIONS))continue;
                        String key=path.toLowerCase(Locale.ROOT);
                        if(normal.equals(key)||normal.endsWith("/"+key)||key.startsWith(normal+"/")||
                           key.endsWith("/"+normal))result.add(path);
                    }
                }
            }
            return Set.copyOf(result);
        }catch(RuntimeException invalid){throw new IOException("Unrecognized OneClient override ownership");}
    }
    static boolean overridesLocation(String value){
        return value.contains("fabric.modsFolder")||value.contains("fabric.addMods")||
               value.contains("-Dfabric.gameDir=")||value.contains("-Duser.dir=")||
               value.contains("-Dfabric.configDir=");
    }
    static void registration(Target t,List<List<String>> rows,Json global)throws IOException{
        registration(t,rows,global,false);
    }
    static void registration(Target t,List<List<String>> rows,Json global,boolean pack)throws IOException{
        eligible(t,pack);
        String leaf=t.root().getFileName().toString();
        int count=0;
        int loader=OneClient.LOADERS.indexOf(t.loader());
        String expected=loader>=0?Integer.toString(loader):t.loader().replaceFirst("^loader-","");
        for(var row:rows){
            if(row.size()!=12)throw new IOException("Invalid registration row");
            if(!row.get(0).equals(t.clusterId())&&!row.get(2).equalsIgnoreCase(leaf))continue;
            count++;
            if(!row.get(0).equals(t.clusterId())||!row.get(2).equals(leaf)||!row.get(1).equals(t.name())||
               !row.get(3).equals(t.game())||!row.get(4).equals(expected)||!row.get(5).equals(t.build())||
               !row.get(6).equals("3")||!pack&&!OneClient.usesClusterMods(t.build()))
                throw new IOException("Registration changed or ambiguous");
            for(String value:List.of(row.get(8),row.get(9),global.str("launch_args"),global.str("launch_env")))
                if(overridesLocation(value)||value.contains("--gameDir")||value.contains("@"))
                    throw new IOException("Launch override or argument file prevents location verification");
        }
        if(count!=1)throw new IOException("Missing or duplicate registered cluster");
    }
    static boolean gameProcess(String command,String[] args){
        String exe=command.substring(Math.max(command.lastIndexOf('/'),command.lastIndexOf('\\'))+1).toLowerCase(Locale.ROOT);
        if(exe.contains("minecraft"))return true;
        if(args==null||args.length==0)return exe.startsWith("java");
        return Arrays.stream(args).anyMatch(a->a.startsWith("net.minecraft.client.")||
            a.equals("cpw.mods.bootstraplauncher.BootstrapLauncher")||a.equals("cpw.mods.modlauncher.Launcher")||
            a.equals("net.neoforged.bootstrap.BootstrapLauncher")||a.endsWith(".KnotClient")||a.endsWith(".KnotServer")||a.startsWith("net.minecraft.server.")||
            a.equals("--gameDir")||a.startsWith("--gameDir=")||a.startsWith("--assetsDir=")||
            a.equals("--assetsDir")||a.startsWith("-Dminecraft.launcher.")||a.startsWith("-Dfabric.modsFolder=")||
            a.startsWith("-Dfabric.gameDir=")||exe.startsWith("java")&&a.startsWith("@"));
    }
}
