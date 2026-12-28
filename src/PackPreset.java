import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.charset.StandardCharsets.UTF_8;

// A user-confirmed, game-files-only import. Never inspect or edit a mod's config.
final class PackPreset {
    enum Mode {
        BAR("Import hotbar"), OPTIONS("Import settings"), BOTH("Import both");
        final String label;
        Mode(String label){this.label=label;}
    }
    final Target target;
    final Path game;
    final Mode mode;
    final PinnedDirectory.Id folder;
    final GameOptions options;
    final GameOptions.Change change;
    final InstallPreset bar;
    final String summary;
    private final PinnedDirectory.Stamp oldBar;
    static Path destination(Target t)throws IOException{
        return t.hotbarRoot()!=null?t.hotbarRoot():UpdateOwnership.sharedDir(t);
    }
    private static GameOptions.Change edits(GameOptions file,String game)throws IOException{
        var doc=PreferenceDocument.options(file.original());
        if(!game.equals(PresetVersions.game(doc.values.get("version")))||doc.duplicates.contains("version"))
            throw new IOException("The pack and options.txt versions differ. Start the pack once and close it.");
        var choices=PreferenceDocument.options(new String(PortablePreset.options(game),UTF_8));
        var changes=new LinkedHashMap<String,String>();
        var counts=new HashMap<String,Integer>();
        doc.spans.forEach((k,v)->counts.merge(k.strip().toLowerCase(Locale.ROOT),v.size(),Integer::sum));
        for(var item:PersonalPreset.ITEMS){
            String key=item.key(),before=doc.values.get(key),after=choices.values.get(key);
            if(!SettingsRules.OPTIONS.equals(item.file())||before==null||after==null||
               counts.getOrDefault(key.toLowerCase(Locale.ROOT),0)!=1)continue;
            var valid=item.valid();
            if(key.equals("ao")&&PresetVersions.id(game)<3218)valid=Set.of("0","1","2")::contains;
            if(key.equals("renderClouds")&&Set.of("true","false","fast").contains(before)){
                after="true";valid=Set.of("true","false","fast")::contains;
            }
            if(valid.test(before)&&valid.test(after)&&!before.equals(after))changes.put(key,after);
        }
        return file.merge(doc.edit(changes),false);
    }
    PackPreset(Target t,Mode mode,Path custom)throws IOException{
        target=t;this.mode=mode;
        if(PresetVersions.id(t.game())<0)throw new IOException("Unsupported Minecraft version for settings.");
        game=destination(t);
        if(!game.equals(game.toRealPath()))throw new IOException("Select the original game folder.");
        try(var dir=new PinnedDirectory(game)){
            folder=dir.id;
            guard();
            var text=new StringBuilder(t.name()+" • "+t.loaderLabel()+" • Minecraft "+t.game()+"\n"+game+"\n");
            if(t.hotbarRoot()==null)text.append("Shared folder. This affects every instance using it.\n");
            boolean seed=mode!=Mode.BAR&&dir.find("options.txt")==null;
            if(seed&&!PresetVersions.destination(t))throw new IOException("Launch this pack once to create its options.txt.");
            options=mode==Mode.BAR||seed?null:GameOptions.open(game.resolve("options.txt"));
            change=options==null?null:edits(options,t.game());
            if(seed)text.append("Create options.txt with built-in settings.\n");
            if(change!=null)text.append("Settings to change • "+change.summary().lines().count()+"\n");
            oldBar=mode==Mode.OPTIONS?null:dir.find("hotbar.nbt");
            SettingsInventory.regular("hotbar.nbt",oldBar);
            if(mode!=Mode.OPTIONS){
                byte[] bytes=InstallPreset.readBar(custom,t.game());
                if(custom==null)text.append(PortablePreset.note(t.game()));
                boolean same=oldBar!=null&&Arrays.equals(bytes,dir.read("hotbar.nbt",oldBar,64000000));
                bar=same?null:new InstallPreset(game,folder,false,custom,ManagedJars.hash(bytes,"SHA-512"),oldBar,"");
                text.append(same?"Hotbar already matches.\n":(oldBar==null?"Add":"Replace")+" hotbar.nbt from "+
                    (custom==null?"the built-in preset":custom)+".\n");
            }else bar=null;
            summary=text+"Existing files will be backed up before replacement. Mods stay unchanged.";
        }
    }
    private void guard()throws IOException{
        SettingsInventory.requireGameClosed();
        if(!target.equals(Target.open(target.root()))||!game.equals(destination(target)))throw SettingsInventory.drift();
        try(var dir=new PinnedDirectory(game)){
            if(!folder.equals(dir.id))throw SettingsInventory.drift();
        }
        if(target.oneClientData()!=null)SettingsInventory.checkPack(target,game,mode!=Mode.BAR,mode!=Mode.OPTIONS);
    }
    private void checkBefore()throws IOException{
        guard();
        try(var dir=new PinnedDirectory(game)){
            if(mode!=Mode.OPTIONS&&!Objects.equals(oldBar,dir.find("hotbar.nbt")))throw SettingsInventory.drift();
            if(mode!=Mode.BAR&&(options==null?dir.find("options.txt")!=null:!options.equals(GameOptions.open(options.path()))))
                throw SettingsInventory.drift();
            if(bar!=null&&!bar.digest().equals(ManagedJars.hash(InstallPreset.readBar(bar.source(),target.game()),"SHA-512")))
                throw SettingsInventory.drift();
        }
    }
    void apply(Consumer<String> log)throws IOException{
        checkBefore();
        if(mode!=Mode.BAR){
            if(options==null){
                byte[] data=PortablePreset.options(target.game());
                try(var dir=new PinnedDirectory(game)){
                    dir.lockSettings();
                    SettingsWrite.previous(dir);
                    Installer.publish(game.resolve("options.txt"),data,this::checkBefore);
                    dir.syncDirectory();
                    if(!Arrays.equals(data,dir.read("options.txt",dir.find("options.txt"),SettingsInventory.LIMIT)))
                        throw SettingsInventory.drift();
                }
                log.accept("Created options.txt.");
            }else if(!change.summary().isEmpty()){
                var backup=options.save(change,this::guard);
                log.accept("Settings saved. Backup  "+backup);
            }else log.accept("No compatible settings need changing.");
        }
        if(bar!=null)bar.writeBar(target.game(),log,this::guard);
        log.accept("Import complete.");
    }
}
