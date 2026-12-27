import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class SettingsWriteChecks {
    static final String OLD="version:4671\nrenderDistance:8\n", NEXT=OLD.replace(":8",":12");
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static void reject(SettingsCopy.Guard task,String expected)throws Exception{
        try{task.check();throw new AssertionError("Expected refusal "+expected);}
        catch(IOException e){check(e.toString().contains(expected),e.toString());}
    }
    static Path seed(Path base,String name,String data)throws Exception{
        var root=Files.createDirectory(base.resolve(name));
        return Files.writeString(root.resolve("options.txt"),data,StandardOpenOption.CREATE_NEW);
    }
    static void editor(Path base)throws Exception{
        String content="version:5141\r\nmaxFps:100\r\nsoundDevice:keep\nunknown:local:only\r\nrenderDistance:8\r\nrenderDistance:8";
        Path file=seed(base,"editor",content);
        var editor=GameOptions.open(file);
        var change=editor.merge("version:5141\nmaxFps:144\nunknown:foreign\nsoundDevice:foreign\nrenderDistance:12\n",true);
        check(change.contents().equals(content.replace(":100",":144").replace(":8",":12")),"lossless import");
        check(change.omitted()==2,"unknown and device omissions counted");
        reject(()->editor.merge("version:1\nmaxFps:144",true),"same options version");
        reject(()->editor.merge(content.replace("5141","2"),false),"version");
        reject(()->editor.merge(content+"\nnewKey:bad",false),"setting names");
        Path backup=editor.save(change,()->{});
        check(Files.readString(backup).equals(content)&&Files.readString(file).equals(change.contents()),"import backup");
        check(Files.getPosixFilePermissions(backup).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")),"backup mode");
        check(Files.getPosixFilePermissions(backup.getParent()).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")),"archive mode");
        reject(()->editor.save(change,()->{}),"changed");
        var reopened=GameOptions.open(file);
        Path next=reopened.save(reopened.merge(change.contents().replace("local:only","manual"),false),()->{});
        check(!backup.equals(next)&&Files.readString(next).equals(change.contents())&&Files.readString(backup).equals(content)&&
            Files.readString(file).contains("unknown:manual"),"second save retains both backups");
        System.out.println("PASS editor, lossless import, permissions, stale save, repeat backup");
    }
    static void adversarial(Path base)throws Exception{
        var file=seed(base,"identity",OLD);
        var editor=GameOptions.open(file);
        var edit=editor.merge(NEXT,false);
        Files.move(file,file.resolveSibling("old"));
        Files.writeString(file,OLD,StandardOpenOption.CREATE_NEW);
        reject(()->editor.save(edit,()->{}),"changed");
        TransferChecks.exact(file,OLD);
        var link=seed(base,"linked",OLD);
        Files.createLink(link.resolveSibling("alias"),link);
        reject(()->GameOptions.open(link),"linked");
        var symlink=Files.createDirectory(base.resolve("symlink")).resolve("options.txt");
        Files.createSymbolicLink(symlink,file);
        reject(()->GameOptions.open(symlink),"linked");
        var t=new TransferChecks(base,"backup-damage");
        reject(()->t.plan().apply((phase,i)->{
            if(i==0&&phase.equals("intent"))
                Files.writeString(TransferChecks.archive(t.first).resolve("original-0"),"damaged",
                    StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING);
        }),"changed");
        TransferChecks.exact(TransferChecks.live(t.first),TransferChecks.BEFORE);
        TransferChecks.exact(TransferChecks.live(t.second),TransferChecks.BEFORE);
        System.out.println("PASS same-byte inode drift, hard link, symlink, backup damage");
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory(Path.of("data").toAbsolutePath(),"settings-");
        System.out.println("Evidence "+base);
        SettingsFixtures.run();
        System.out.println("PASS comparison, identity and drift fixtures");
        editor(base);
        adversarial(base);
        TransferChecks.run(base);
    }
}
