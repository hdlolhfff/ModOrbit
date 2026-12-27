import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

// One operation for every category combination. Never snapshot someone's
// inventory into the release or treat an arbitrary older save as current.
record InstallPreset(Path game, PinnedDirectory.Id folder, Path source, String digest,
                     PinnedDirectory.Stamp previous, String details) {
    private static final String BAR="hotbar.nbt";
    static InstallPreset preview(Target t,Consumer<String> log)throws IOException{
        Path game=GameOptions.destination(t).getParent();
        try(var dir=new PinnedDirectory(game)){
            String scope=(t.hotbarRoot()==null?"SHARED by multiple instances":"Dedicated")+" folder\n"+game;
            String settings="Apply compatible personal settings with backups.";
            if(t.oneClientData()==null||PresetVersions.id(t.game())<0)
                return new InstallPreset(game,dir.id,null,null,null,scope+"\nNo supported OneClient preset.");
            Path custom=t.oneClientData().resolve("modorbit-hotbars").resolve(t.game()).resolve(BAR);
            Path src=Files.notExists(custom,NOFOLLOW_LINKS)?t.oneClientData().resolve(".minecraft").resolve(BAR):custom;
            String text=scope+"\n"+settings+"\n";
            try{
                if(game.resolve(BAR).equals(src)){
                    if(Files.isRegularFile(src,NOFOLLOW_LINKS))
                        return new InstallPreset(game,dir.id,null,null,null,text+"The main hotbar already applies here.");
                    throw new IOException("No local hotbar found");
                }
                byte[] data=readBar(src,t.game());
                var before=dir.find(BAR);
                SettingsInventory.regular(BAR,before);
                if(before!=null&&Arrays.equals(data,dir.read(BAR,before,64000000)))
                    return new InstallPreset(game,dir.id,null,null,null,text+"Hotbar already matches.");
                return new InstallPreset(game,dir.id,src,ManagedJars.hash(data,"SHA-512"),before,
                    text+(before==null?"Add":"Back up and replace")+" hotbar.nbt from\n"+src);
            }catch(IOException e){
                log.accept("HOTBAR  "+e.getMessage()+". For this release use "+custom);
                return new InstallPreset(game,dir.id,null,null,null,text+"No compatible local hotbar. Existing hotbar stays unchanged.");
            }
        }
    }
    private static byte[] readBar(Path src,String version)throws IOException{
        try(var dir=new PinnedDirectory(src.getParent())){
            var entry=dir.find(BAR);
            SettingsInventory.regular(BAR,entry);
            if(entry==null)throw new IOException("No source hotbar");
            byte[] data=dir.read(BAR,entry,64000000);
            Hotbar.verify(data,version);
            return data;
        }
    }
    void guard(Target target)throws IOException{
        SettingsInventory.requireGameClosed();
        if(!GameOptions.destination(target).getParent().equals(game))throw SettingsInventory.drift();
        try(var d=new PinnedDirectory(game)){
            if(!folder.equals(d.id))throw SettingsInventory.drift();
        }
    }
    void apply(Target t,Consumer<String> log)throws IOException{
        if(t.oneClientData()==null||PresetVersions.id(t.game())<0)return;
        guard(t);
        // Inspect again after publication so newly installed providers count.
        var review=PresetReview.open(List.of(t),game);
        review.notices.forEach(log);
        var changes=new LinkedHashSet<Integer>();
        for(var row:review.rows)if(row.state()==PresetReview.State.CHANGE)changes.add(row.index());
        if(!changes.isEmpty()){
            var result=review.save(changes);
            log.accept("SETTINGS  Applied "+changes.size()+" changes. Backups "+result.backups());
        }else log.accept("SETTINGS  No applicable changes.");
        if(source==null)return;
        var ownership=UpdateOwnership.preview(t);
        if(!ownership.linkedPackHash().isBlank()||!ownership.packWants().isEmpty()||
            ownership.overrideOwners().keySet().stream().anyMatch(k->k.equalsIgnoreCase(BAR)))
            throw new IOException("Hotbar protected by launcher ownership.");
        var inventory=new SettingsInventory(t,(cluster,path)->path.equals(game));
        if(!inventory.game.equals(game)||inventory.owned.contains(BAR))throw new IOException("Hotbar is protected.");
        byte[] data=readBar(source,t.game());
        if(!digest.equals(ManagedJars.hash(data,"SHA-512")))throw SettingsInventory.drift();
        try(var dir=new PinnedDirectory(game)){
            dir.lockSettings();
            PinnedDirectory.Check check=()->{
                guard(t);
                if(!dir.id.equals(folder)||!Objects.equals(dir.find(BAR),previous)||
                    !ownership.equals(UpdateOwnership.preview(t)))throw SettingsInventory.drift();
            };
            check.run();
            if(previous==null){
                Installer.publish(game.resolve(BAR),data,check);
            }else{
                byte[] old=dir.read(BAR,previous,64000000);
                try(var backup=dir.createArchive("modorbit-hotbar-backup-"+UUID.randomUUID())){
                    backup.createProtected(BAR,old);
                    log.accept("HOTBAR  Original saved to "+backup.path.resolve(BAR));
                    var next=backup.createProtected("exchange.nbt",data);
                    dir.exchange(BAR,previous,backup,"exchange.nbt",next,check);
                    dir.syncDirectory();backup.syncDirectory();
                    if(!dir.find(BAR).id().equals(next.id())||!backup.find("exchange.nbt").id().equals(previous.id()))
                        throw new IOException("Hotbar changed during replacement. Review "+backup.path);
                }
            }
            if(!Arrays.equals(data,dir.read(BAR,dir.find(BAR),64000000)))throw SettingsInventory.drift();
            log.accept("HOTBAR  Installed "+game.resolve(BAR));
        }
    }
}
