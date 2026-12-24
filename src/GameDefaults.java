import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

// These resources are part of the release JAR, not read from the user's Desktop at runtime.
final class GameDefaults {
    static final String SOURCE_GAME = "1.21.11";
    static final int SOURCE_VERSION = 4671;
    static final List<String> NAMES = List.of("hotbar.nbt","options.txt");

    record Prepared(Path directory,List<UpdateFiles.Replacement> changes,List<String> report) {
        void recheck() throws IOException {
            if(changes.isEmpty())return;
            Target.validateDirectory(directory,"Game");
            if(!Files.isDirectory(directory,NOFOLLOW_LINKS))throw new IOException("Game directory is missing.");
            for(var change:changes){
                UpdateFiles.checkOriginal(directory.resolve(change.name()),change.original());
                UpdateFiles.requireHash(change.staged(),change.replacement());
            }
        }

        void install(UpdateFiles.Check targetCheck,Consumer<String> log)throws IOException{
            if(changes.isEmpty())return;
            UpdateFiles.applySettings(directory,changes,()->{targetCheck.run();recheck();},log,UpdateFiles::atomicSwap);
        }
    }

    static Prepared prepare(Target target,String game,Path stage,boolean preserveExisting) {
        Path directory=target.gameRoot();
        List<String> rows=new ArrayList<>();
        List<UpdateFiles.Replacement> changes=new ArrayList<>();
        try{
            boolean older=Versions.parse(game).compareTo(Versions.parse(SOURCE_GAME))<0;
            if(directory==null)throw new IOException("The instance has no verified game directory.");
            Target.validateDirectory(directory,"Game");
            if(!Files.isDirectory(directory,NOFOLLOW_LINKS))throw new IOException("The game directory does not exist.");
            for(String name:NAMES){
                Path dest=directory.resolve(name);
                if(!Files.notExists(dest,NOFOLLOW_LINKS) &&
                    (preserveExisting || !Files.isRegularFile(dest,NOFOLLOW_LINKS) || !ModEntry.singleLink(dest))){
                    rows.add("PRESERVED  "+dest+"  (linked mods or shared settings)");
                    continue;
                }
                if(older&&name.equals("options.txt")){
                    rows.add("SKIP  "+dest+"  (Minecraft "+SOURCE_GAME+" options cannot safely downgrade. Existing file stays in place.)");
                    continue;
                }
                if(older)
                    rows.add("WARNING  "+name+" uses Minecraft "+SOURCE_GAME+" item data that may not work in "+game+". ModOrbit uses the bundled file as-is.");
                byte[] content=resource(name);
                String old=null;
                if(!Files.notExists(dest,NOFOLLOW_LINKS)){
                    if(!Files.isRegularFile(dest,NOFOLLOW_LINKS))
                        throw new IOException("Destination is linked or not a regular file: "+dest);
                    old=UpdateFiles.hash(dest,"SHA-512");
                }
                Path staged=Files.createTempFile(stage,"defaults-",".tmp");
                Files.write(staged,content);
                String next=UpdateFiles.hash(staged,"SHA-512");
                if(next.equals(old)){
                    rows.add("PRESERVED  "+dest+"  (identical)");
                }else{
                    changes.add(new UpdateFiles.Replacement(name,old,staged,next));
                    rows.add("READY  "+dest+(old==null?"  (create)":"  (backup, then replace)"));
                }
            }
            return new Prepared(directory,List.copyOf(changes),List.copyOf(rows));
        }catch(IOException | RuntimeException ex){
            return new Prepared(directory,List.of(),NAMES.stream()
                .map(name->"SKIP  "+name+"  "+ex.getMessage()).toList());
        }
    }

    private static byte[] resource(String name)throws IOException{
        final int limit=name.equals("hotbar.nbt")?64000000:1000000;
        try(var in=GameDefaults.class.getResourceAsStream("/game-defaults/"+name)){
            if(in==null)throw new IOException("This build does not contain the Desktop defaults.");
            byte[] data=in.readNBytes(limit+1);
            if(data.length>limit)throw new IOException("Bundled game file is too large: "+name);
            if(name.equals("hotbar.nbt"))Hotbar.verify(data,SOURCE_GAME);
            else{
                String options=new String(data,StandardCharsets.UTF_8);
                if(!options.lines().filter(line->line.startsWith("version:")).toList().equals(List.of("version:"+SOURCE_VERSION)))
                    throw new IOException("Bundled options.txt does not declare DataVersion "+SOURCE_VERSION+".");
            }
            return data;
        }
    }

    public static void main(String[] args)throws IOException{
        for(String name:NAMES)resource(name);
        System.out.println("Verified both bundled Minecraft "+SOURCE_GAME+" game files.");
    }
}
