import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Both native implementations, with ordinary temp-directory permissions as in 2.x/3.x.
final class LegacyBackupChecks {
    static final String OLD="version:4671\nguiScale:4\n", NEXT=OLD.replace("guiScale:4","guiScale:3");
    static String hash(String data)throws IOException{return ManagedJars.hash(data.getBytes(UTF_8),"SHA-512");}
    static String addedBar()throws IOException{return "ABSENT  "+hash("bar")+"  hotbar.nbt\n";}
    static Path legacy(Path root,String journal)throws IOException{
        Path archive=Files.createTempDirectory(root,SettingsWrite.PREFIX);
        Files.createDirectory(archive.resolve("originals"));
        Files.writeString(archive.resolve("recovery.txt"),journal);
        return archive;
    }
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static Path save(Path game,String text)throws IOException{
        var options=GameOptions.open(game.resolve("options.txt"));
        return options.save(options.merge(text,false),()->{});
    }
    static void upgrade(Path base)throws Exception{
        Path game=Files.createDirectory(base.resolve("game"));
        Files.writeString(game.resolve("options.txt"),OLD);
        Files.writeString(game.resolve("hotbar.nbt"),"bar");
        var first=legacy(game,addedBar());
        var backup=save(game,NEXT);
        check(Files.readString(backup).equals(OLD),"Missing new backup");
        check(Files.readString(game.resolve("options.txt")).equals(NEXT),"Settings unchanged");
        check(Files.readString(game.resolve("hotbar.nbt")).equals("bar"),"Hotbar changed");
        // Earlier versions removed pending after success. Minecraft can edit both files later.
        String rows=hash("older bar")+"  "+hash("newer bar")+"  hotbar.nbt\r\n"+
            hash("older options")+"  "+hash("newer options")+"  options.txt\r\n";
        var second=legacy(game,rows);
        Files.writeString(second.resolve("originals/hotbar.nbt"),"older bar");
        Files.writeString(second.resolve("originals/options.txt"),"older options");
        Files.writeString(game.resolve("hotbar.nbt"),"edited in Minecraft");
        var repeat=save(game,OLD);
        check(!backup.equals(repeat)&&Files.readString(repeat).equals(NEXT),"Repeat import");
        check(Files.readString(first.resolve("recovery.txt")).equals(addedBar())&&
              Files.readString(second.resolve("recovery.txt")).equals(rows)&&
              Files.readString(second.resolve("originals/options.txt")).equals("older options")&&
              Files.readString(second.resolve("originals/hotbar.nbt")).equals("older bar")&&
              !Files.exists(first.resolve("PLAN"))&&!Files.exists(second.resolve("COMPLETE")),"Legacy backup modified");
        try(var dir=new PinnedDirectory(game)){SettingsWrite.previous(dir);}
    }
    interface Damage {void apply(Path archive)throws IOException;}
    static void blocked(Path base,String name,Damage damage)throws Exception{
        var game=Files.createDirectory(base.resolve(name));
        Files.writeString(game.resolve("options.txt"),OLD);
        var archive=legacy(game,addedBar());
        damage.apply(archive);
        Set<Path> before;
        try(var entries=Files.list(game)){before=Set.copyOf(entries.toList());}
        try{save(game,NEXT);throw new AssertionError("Accepted "+name);}
        catch(IOException e){
            check(e.getMessage().contains("Unresolved archive")||e.getMessage().contains(".modorbit-settings.lock"),
                "Wrong failure for "+name+": "+e);
            check(!e.getMessage().contains("Check for "+SettingsWrite.PREFIX),"Reported a nonexistent backup");
        }
        try(var entries=Files.list(game)){check(before.equals(Set.copyOf(entries.toList())),"New archive for "+name);}
        check(Files.readString(game.resolve("options.txt")).equals(OLD),"Changed settings for "+name);
    }
    static void rejectUnsafe(Path base)throws Exception{
        blocked(base,"active",a->Files.createFile(a.getParent().resolve(".modorbit-settings.lock")));
        blocked(base,"pending",a->Files.createDirectory(a.resolve("pending")));
        blocked(base,"mixed",a->Files.writeString(a.resolve("PLAN"),"interrupted"));
        blocked(base,"unknown",a->Files.writeString(a.resolve("extra"),""));
        blocked(base,"uuid",a->Files.move(a,a.resolveSibling(SettingsWrite.PREFIX+UUID.randomUUID())));
        blocked(base,"empty",a->Files.writeString(a.resolve("recovery.txt"),""));
        blocked(base,"bad-hash",a->Files.writeString(a.resolve("recovery.txt"),"ABSENT  x  hotbar.nbt\n"));
        blocked(base,"path",a->Files.writeString(a.resolve("recovery.txt"),addedBar().replace("hotbar","../hotbar")));
        blocked(base,"duplicate",a->Files.writeString(a.resolve("recovery.txt"),addedBar()+addedBar()));
        blocked(base,"unexpected-backup",a->Files.writeString(a.resolve("originals/hotbar.nbt"),"extra"));
        blocked(base,"missing-backup",a->Files.writeString(a.resolve("recovery.txt"),addedBar().replace("ABSENT",hash("before"))));
        blocked(base,"bad-backup",a->{
            Files.writeString(a.resolve("recovery.txt"),addedBar().replace("ABSENT",hash("before")));
            Files.writeString(a.resolve("originals/hotbar.nbt"),"changed");
        });
        blocked(base,"linked",a->Files.createLink(a.resolveSibling("alias"),a.resolve("recovery.txt")));
        blocked(base,"linked-backup",a->{
            Files.writeString(a.resolve("recovery.txt"),addedBar().replace("ABSENT",hash(OLD)));
            Files.createLink(a.resolve("originals/hotbar.nbt"),Files.writeString(a.resolveSibling("other.txt"),OLD));
        });
        if(File.separatorChar=='/')blocked(base,"symlink",a->{
            Files.move(a.resolve("originals"),a.resolveSibling("outside"));
            Files.createSymbolicLink(a.resolve("originals"),a.resolveSibling("outside"));
        });
        blocked(base,"interrupted",a->{
            try(var root=new PinnedDirectory(a.getParent());var dir=root.createArchive(SettingsWrite.PREFIX+UUID.randomUUID())){
                dir.createProtected("PLAN",(dir.path.getFileName()+"\n").getBytes(UTF_8));
            }
        });
        blocked(base,"invalid-receipt",a->{
            try(var root=new PinnedDirectory(a.getParent());var dir=root.createArchive(SettingsWrite.PREFIX+UUID.randomUUID())){
                dir.createProtected("PLAN",(dir.path.getFileName()+"\n").getBytes(UTF_8));
                dir.createProtected("COMPLETE","wrong\n".getBytes(UTF_8));
            }
        });
    }
    public static void main(String[] args)throws Exception{
        var base=Files.createTempDirectory("modorbit-legacy-").toRealPath();
        try{
            upgrade(base);
            rejectUnsafe(base);
            System.out.println("PASS legacy settings upgrades, repeat saves and interrupted or damaged archives");
        }finally{
            try(var paths=Files.walk(base)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }
}
