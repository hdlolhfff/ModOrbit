import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

// One operation for every category combination. A null source with a digest
// selects the built-in hotbar. A null digest means no hotbar write.
record InstallPreset(Path game, PinnedDirectory.Id folder, boolean seed, Path source, String digest,
                     PinnedDirectory.Stamp previous, String details) {
    private static final String BAR="hotbar.nbt";
    static InstallPreset preview(Target t,Consumer<String> log)throws IOException{
        Path game=GameOptions.destination(t).getParent();
        try(var dir=new PinnedDirectory(game)){
            String scope=(t.hotbarRoot()==null?"SHARED by multiple instances":"Dedicated")+" folder\n"+game;
            boolean seed=PresetVersions.destination(t)&&dir.find(SettingsRules.OPTIONS)==null;
            String settings=seed?"Create options.txt from built-in settings.":"Apply compatible built-in settings with backups.";
            if(t.oneClientData()==null||PresetVersions.id(t.game())<0)
                return new InstallPreset(game,dir.id,seed,null,null,null,scope+"\nNo supported OneClient preset.");
            String text=scope+"\n"+settings+"\n"+PortablePreset.note(t.game());
            try{
                byte[] data=readBar(null,t.game());
                var before=dir.find(BAR);
                SettingsInventory.regular(BAR,before);
                if(before!=null&&Arrays.equals(data,dir.read(BAR,before,64000000)))
                    return new InstallPreset(game,dir.id,seed,null,null,null,text+"Hotbar already matches.");
                return new InstallPreset(game,dir.id,seed,null,ManagedJars.hash(data,"SHA-512"),before,
                    text+(before==null?"Add":"Back up and replace")+" hotbar.nbt from the built-in "+t.game()+" preset");
            }catch(IOException e){
                log.accept("HOTBAR  "+e.getMessage());
                return new InstallPreset(game,dir.id,seed,null,null,null,text+"No compatible hotbar. Existing hotbar stays unchanged.");
            }
        }
    }
    static byte[] readBar(Path src,String version)throws IOException{
        if(src==null)return PortablePreset.bar(version);
        if(!src.isAbsolute()||src.getFileName()==null||!src.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".nbt"))
            throw new IOException("Choose a hotbar .nbt file.");
        try(var dir=new PinnedDirectory(src.getParent())){
            String name=src.getFileName().toString();
            var entry=dir.find(name);
            SettingsInventory.regular(name,entry);
            if(entry==null)throw new IOException("No source hotbar");
            byte[] data=dir.read(name,entry,64000000);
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
    private void seedOptions(Target t)throws IOException{
        byte[] bytes=PortablePreset.options(t.game());
        try(var dir=new PinnedDirectory(game);var scratch=new PinnedDirectory.Scratch(bytes)){
            dir.lockSettings();
            dir.publish(SettingsRules.OPTIONS,scratch,()->{
                guard(t);
                if(!folder.equals(dir.id)||dir.find(SettingsRules.OPTIONS)!=null)throw SettingsInventory.drift();
                SettingsWrite.previous(dir);
                SettingsInventory.checkNewOptions(t,game);
                var owner=UpdateOwnership.preview(t);
                if(!owner.linkedPackHash().isBlank()||!owner.packWants().isEmpty()||
                    owner.overrideOwners().keySet().stream().anyMatch(SettingsRules.OPTIONS::equalsIgnoreCase))
                    throw new IOException("Options protected by launcher ownership.");
            });
            dir.syncDirectory();
            var stamp=dir.find(SettingsRules.OPTIONS);
            SettingsInventory.regular(SettingsRules.OPTIONS,stamp);
            if(!Arrays.equals(bytes,dir.read(SettingsRules.OPTIONS,stamp,SettingsInventory.LIMIT)))
                throw SettingsInventory.drift();
        }
    }
    void apply(Target t,Consumer<String> log)throws IOException{
        if(t.oneClientData()==null||PresetVersions.id(t.game())<0)return;
        guard(t);
        if(seed){
            seedOptions(t);
            log.accept("SETTINGS  Created options.txt from the built-in preset.");
        }
        // Inspect again after publication so newly installed providers count.
        var review=PresetReview.open(List.of(t),game);
        review.notices.forEach(log);
        var changes=new LinkedHashSet<Integer>();
        for(var row:review.rows)if(row.state()==PresetReview.State.CHANGE)changes.add(row.index());
        if(!changes.isEmpty()){
            var result=review.save(changes);
            log.accept("SETTINGS  Applied "+changes.size()+" changes. Backups "+result.backups());
        }else log.accept("SETTINGS  No applicable changes.");
        if(digest==null)return;
        var ownership=UpdateOwnership.preview(t);
        if(!ownership.linkedPackHash().isBlank()||!ownership.packWants().isEmpty()||
            ownership.overrideOwners().keySet().stream().anyMatch(k->k.equalsIgnoreCase(BAR)))
            throw new IOException("Hotbar protected by launcher ownership.");
        writeBar(t.game(),log,()->{
            guard(t);
            SettingsInventory.checkHotbar(t,game);
            if(!ownership.equals(UpdateOwnership.preview(t)))throw SettingsInventory.drift();
        });
    }
    void writeBar(String version,Consumer<String> log,PinnedDirectory.Check validate)throws IOException{
        byte[] data=readBar(source,version);
        if(!digest.equals(ManagedJars.hash(data,"SHA-512")))throw SettingsInventory.drift();
        try(var dir=new PinnedDirectory(game)){
            dir.lockSettings();
            PinnedDirectory.Check check=()->{
                validate.run();
                if(!dir.id.equals(folder)||!Objects.equals(dir.find(BAR),previous))throw SettingsInventory.drift();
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
