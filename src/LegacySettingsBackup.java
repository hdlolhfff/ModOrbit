import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

// ModOrbit 2.x/3.x used Files.createTempDirectory and a journal instead of PLAN/COMPLETE.
// Never write into these directories, restore from them or turn them into modern receipts.
final class LegacySettingsBackup {
    private static final String LOCK=".modorbit-settings.lock", JOURNAL="recovery.txt";
    private static final Pattern ROW=Pattern.compile("(ABSENT|[0-9a-f]{128})  ([0-9a-f]{128})  (hotbar\\.nbt|options\\.txt)");

    static boolean named(String entry){
        if(!entry.startsWith(SettingsWrite.PREFIX))return false;
        String suffix=entry.substring(SettingsWrite.PREFIX.length());
        if(!suffix.matches("0|[1-9][0-9]{0,19}"))return false;
        try{Long.parseUnsignedLong(suffix);return true;}
        catch(NumberFormatException invalid){return false;}
    }
    static void requireIdle(PinnedDirectory root)throws IOException{
        if(root.find(LOCK)!=null)
            throw new IOException("An older import may still be active. Close other ModOrbit windows and review "+root.path.resolve(LOCK));
    }
    private static void check(boolean ok,String reason)throws IOException{
        if(!ok)throw new IOException(reason);
    }
    private static Set<String> entries(PinnedDirectory dir)throws IOException{
        var names=new HashSet<>(dir.names());
        // Browsing a backup in Finder can add a metadata file.
        if(names.remove(".DS_Store"))SettingsInventory.regular(".DS_Store",dir.find(".DS_Store"));
        return names;
    }
    static void verify(PinnedDirectory archive)throws IOException{
        // Windows temp directories inherited the user's ACL. Only modern receipts
        // require the protected ACL. Darwin temp directories were already private.
        if(File.separatorChar=='/')archive.privateArchive();
        var start=archive.current();
        var names=entries(archive);
        // The old writer removed pending only after verifying every replacement.
        // A failed or rolled-back import keeps it, even when the directory is empty.
        check(!names.contains("pending"),"The older import still has a pending folder.");
        check(names.equals(Set.of(JOURNAL,"originals")),"Unexpected or incomplete older backup.");
        var journal=archive.find(JOURNAL);
        check(journal!=null&&journal.size()<=1024,"Missing or oversized recovery.txt.");
        String text=SettingsWrite.contents(archive,JOURNAL,journal);
        var originals=new HashMap<String,String>();
        var seen=new HashSet<String>();
        check(text.endsWith("\n"),"Truncated recovery.txt.");
        for(String line:text.lines().toList()){
            var row=ROW.matcher(line);
            check(row.matches()&&seen.add(row.group(3))&&!row.group(1).equals(row.group(2)),"Invalid recovery.txt entry.");
            if(!row.group(1).equals("ABSENT"))originals.put(row.group(3),row.group(1));
        }
        var folder=archive.find("originals");
        try(var saved=new PinnedDirectory(archive.path.resolve("originals"))){
            check(saved.current().equals(folder)&&saved.id.device()==archive.id.device(),"Originals folder changed.");
            check(entries(saved).equals(originals.keySet()),"Saved files disagree with recovery.txt.");
            for(var item:originals.entrySet()){
                String file=item.getKey();
                var stamp=saved.find(file);
                check(stamp!=null&&stamp.regular()&&stamp.links()==1,"Missing or linked original "+file);
                int limit=file.equals("hotbar.nbt")?64000000:SettingsInventory.LIMIT;
                check(ManagedJars.hash(saved.read(file,stamp,limit),"SHA-512").equals(item.getValue()),
                    "Original does not match recovery.txt for "+file);
            }
            archive.require("originals",folder);
        }
        // The current game files may have changed many times since this backup.
        archive.require(JOURNAL,journal);
        check(start.equals(archive.current()),"Older backup changed during review.");
    }
}
