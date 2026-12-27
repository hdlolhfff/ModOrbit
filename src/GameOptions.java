import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;

record GameOptions(Path path,String original,PinnedDirectory.Id parent,PinnedDirectory.Stamp stamp) {
    public String toString(){return path.toString();}
    static Path destination(Target target) throws IOException {
        Path dir;
        if (target == null) {
            Path data=OneClient.defaultData();
            if(data==null || !OneClient.isData(data))
                throw new IOException("Select an instance or locate OneClient with Browse.");
            dir=data.resolve(".minecraft");
        } else {
            target.revalidate();
            dir=target.hotbarRoot()!=null ? target.hotbarRoot() : UpdateOwnership.sharedDir(target);
        }
        if(!dir.toRealPath().equals(dir))throw new IOException("Game folder is redirected.");
        return dir.resolve("options.txt");
    }

    static String read(Path file)throws IOException{
        Path p=file.toAbsolutePath();
        try(var d=new PinnedDirectory(p.getParent())){
            String leaf=p.getFileName().toString();
            return SettingsWrite.contents(d,leaf,d.find(leaf));
        }
    }
    static GameOptions open(Path file)throws IOException{
        Path p=file.toAbsolutePath();
        if(!p.getFileName().toString().equals("options.txt"))throw new IOException("Expected options.txt");
        try(var d=new PinnedDirectory(p.getParent())){
            var stamp=d.find("options.txt");
            var data=SettingsWrite.contents(d,"options.txt",stamp);
            if(parse(data).values.getOrDefault("version","").isBlank())throw new IOException("Missing Minecraft options version.");
            return new GameOptions(p,data,d.id,stamp);
        }
    }
    private static PreferenceDocument parse(String text)throws IOException{
        try{return PreferenceDocument.options(text);}
        catch(IllegalArgumentException bad){throw new IOException("Malformed or conflicting duplicate options",bad);}
    }
    // Manual editor conveniences only. The cross-version comparison table is never consulted.
    private static final Map<String,Predicate<String>> IMPORT=Map.of(
        "maxFps",SettingsRules.number(10,260,true),
        "renderDistance",SettingsRules.number(2,32,true),
        "simulationDistance",SettingsRules.number(2,32,true),
        "enableVsync",SettingsRules.BOOL,
        "entityShadows",SettingsRules.BOOL,
        "showSubtitles",SettingsRules.BOOL);
    record Change(String contents,String summary,int omitted){
        public String toString(){return "Reviewed editor change";}
    }
    Change merge(String edited,boolean importing)throws IOException{
        return mergeInto(original,edited,importing);
    }
    Change mergeInto(String base,String edited,boolean importing)throws IOException{
        var document=parse(base);
        var before=document.values;
        var input=parse(edited).values;
        if(!importing&&!before.keySet().equals(input.keySet()))
            throw new IOException("Edit values only. Keep all existing setting names.");
        if(!importing&&!Objects.equals(before.get("version"),input.get("version")))
            throw new IOException("Keep the current Minecraft options version.");
        if(importing&&!Objects.equals(before.get("version"),input.get("version")))
            throw new IOException("Import requires the same options version. Cross-version import is unavailable.");
        int omitted=0;
        if(importing)for(String key:input.keySet())if(!before.containsKey(key))omitted++;
        var edits=new LinkedHashMap<String,String>();
        var summary=new StringBuilder();
        for(var key:before.keySet()){
            String value=input.get(key);
            if(value==null||value.equals(before.get(key)))continue;
            if(importing){
                var valid=IMPORT.get(key);
                if(valid==null||!valid.test(value)||!valid.test(before.get(key))){omitted++;continue;}
            }
            edits.put(key,value);
            summary.append(SettingsIdentity.display(key)).append("   ").append(SettingsIdentity.display(before.get(key)))
                .append("  →  ").append(SettingsIdentity.display(value)).append('\n');
        }
        return new Change(document.edit(edits),summary.toString(),omitted);
    }
    Path save(Change change)throws IOException{return save(change,SettingsInventory::closed);}
    Path save(Change change,SettingsCopy.Guard guard)throws IOException{
        var verified=merge(change.contents(),false);
        if(verified.summary().isEmpty()||!verified.contents().equals(change.contents()))
            throw new IOException("No valid settings change");
        var edit=new SettingsWrite.Edit(path.getParent(),parent,"options.txt",parent,stamp,original,verified.contents());
        return SettingsWrite.apply(List.of(edit),(installed,archives)->guard.check(),(phase,index)->{}).backups().getFirst();
    }
}
