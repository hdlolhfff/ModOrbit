import java.nio.file.*;
import java.nio.file.attribute.*;
import java.io.IOException;
import java.util.*;

// Exercise the Windows replacement path even in builds without the private hotbar preset.
final class WindowsExchangeChecks {
    static List<AclEntry> acl(Path file)throws Exception{
        return Files.getFileAttributeView(file,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).getAcl();
    }
    static void check(boolean ok,String reason){
        if(!ok)throw new AssertionError(reason);
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory("modorbit-exchange-").toRealPath();
        try(var root=new PinnedDirectory(base)){
            // A normal file inherits all of its permissions from its parent.
            Path file=Files.writeString(base.resolve("options.txt"),"version:4671\nguiScale:4\n");
            var originalAcl=acl(file);
            for(String scale:List.of("3","2")){
                var editor=GameOptions.open(file);
                var change=editor.merge("version:4671\nguiScale:"+scale+"\n",false);
                Path saved=editor.save(change,()->{});
                check(GameOptions.open(file).original().equals(change.contents()),"Cannot reopen imported settings");
                check(acl(file).equals(originalAcl),"Live permissions changed from "+originalAcl+" to "+acl(file));
                check(Files.readString(saved).equals(editor.original()),"Backup changed");
                try(var archive=new PinnedDirectory(saved.getParent())){
                    archive.privateArchive();
                    check(acl(saved).equals(acl(archive.path))&&acl(saved.resolveSibling("exchange-0")).equals(acl(saved)),
                        "Backup files must stay private");
                }
                SettingsWrite.previous(root);
            }
            // Pre-existing private files must not acquire permissions from the game folder.
            try(var archive=root.createArchive("private")){
                var before=archive.createProtected("hotbar.nbt",new byte[]{1});
                Path bar=Files.move(archive.path.resolve("hotbar.nbt"),base.resolve("hotbar.nbt"));
                var next=archive.createProtected("exchange.nbt",new byte[]{2});
                root.exchange("hotbar.nbt",before,archive,"exchange.nbt",next,()->{});
                check(acl(bar).equals(acl(archive.path)),"Hotbar permissions changed from "+acl(archive.path)+" to "+acl(bar));
                check(Arrays.equals(Files.readAllBytes(bar),new byte[]{2}),"Wrong hotbar");
                // Simulate another program holding the destination open without delete sharing.
                try(var lock=Files.newInputStream(bar,com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)){
                    try{
                        root.exchange("hotbar.nbt",next,archive,"exchange.nbt",before,()->{});
                        throw new AssertionError("Replaced a locked file");
                    }catch(IOException expected){
                        root.require("hotbar.nbt",next);
                        archive.require("exchange.nbt",before);
                        check(lock.read()==2,"Locked file changed");
                    }
                }
            }
            check(root.names().stream().noneMatch(n->n.endsWith(".tmp")),"Left a staging file");
            System.out.println("PASS Windows repeated settings import, hotbar replacement and backup permissions");
        }finally{
            try(var paths=Files.walk(base)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }
}
