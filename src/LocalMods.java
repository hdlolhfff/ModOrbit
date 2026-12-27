import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

// Per-preview index. Only names and sizes are collected up front. A candidate
// never influences which version is selected or what gets installed.
final class LocalMods {
    private final Map<Long,List<Path>> sizes=new HashMap<>();
    private final Map<String,List<Path>> names=new HashMap<>();
    private final Set<Path> visited=new HashSet<>();
    private final Path target;
    private int count;
    private LocalMods(Path target){this.target=target;}
    int count(){return count;}

    static LocalMods scan(Path target,Path oneClient,Path home,Path support,String game)throws IOException{
        var index=new LocalMods(target);
        if(oneClient!=null){
            index.instances(oneClient.resolve(OneClient.CLUSTERS),"mods");
            // Cluster JAR links are never followed. Inspect the actual package store.
            index.folder(oneClient.resolve("metadata/packages/mods"),3);
        }
        for(Path base:List.of(support.resolve("minecraft"),support.resolve(".minecraft"),home.resolve(".minecraft"))){
            index.folder(base.resolve("mods"),0);
            if(Target.isSupportedGame(game))index.folder(base.resolve("mods").resolve(game),0);
        }
        index.instances(support.resolve("PrismLauncher/instances"),"minecraft/mods",".minecraft/mods");
        index.instances(support.resolve("ModrinthApp/profiles"),"mods");
        index.instances(support.resolve("com.modrinth.theseus/profiles"),"mods");
        index.instances(home.resolve("curseforge/minecraft/Instances"),"mods");
        index.folder(home.resolve("Downloads"),0);
        return index;
    }
    private void instances(Path root,String... subfolders)throws IOException{
        if(!directory(root))return;
        try(var dirs=Files.newDirectoryStream(root)){
            for(Path instance:dirs){
                PreviewWork.checkpoint();
                if(directory(instance))for(String sub:subfolders)folder(instance.resolve(sub),0);
            }
        }catch(InterruptedIOException cancelled){throw cancelled;}
        catch(IOException|DirectoryIteratorException|SecurityException ignored){/* optional source */}
    }
    private static boolean directory(Path dir){
        try{return Files.isDirectory(dir,NOFOLLOW_LINKS)&&dir.toRealPath().equals(dir);}
        catch(IOException|SecurityException unavailable){return false;}
    }
    private void folder(Path dir,int depth)throws IOException{
        PreviewWork.checkpoint();
        if(dir.equals(target)||!visited.add(dir)||!directory(dir))return;
        try(var entries=Files.newDirectoryStream(dir)){
            for(Path file:entries){
                PreviewWork.checkpoint();
                String name=file.getFileName().toString().toLowerCase(Locale.ROOT);
                if(name.startsWith("."))continue;
                if(depth>0&&Files.isDirectory(file,NOFOLLOW_LINKS)){
                    folder(file,depth-1);
                    continue;
                }
                if(!name.endsWith(".jar"))continue;
                BasicFileAttributes attr;
                try{attr=Files.readAttributes(file,BasicFileAttributes.class,NOFOLLOW_LINKS);}
                catch(IOException|SecurityException unavailable){continue;}
                if(!attr.isRegularFile()||attr.size()<1||attr.size()>Resolver.LIMIT)continue;
                names.computeIfAbsent(name,k->new ArrayList<>()).add(file);
                sizes.computeIfAbsent(attr.size(),k->new ArrayList<>()).add(file);
                count++;
            }
        }catch(InterruptedIOException cancelled){throw cancelled;}
        catch(IOException|DirectoryIteratorException|SecurityException ignored){/* optional source */}
    }
    byte[] find(String name,long size,String hash)throws IOException{
        // Published size also finds renamed files. Without it, only look at
        // matching names. In either case SHA-512 decides whether to reuse.
        var candidates=sizes.getOrDefault(size,List.of());
        if(size<=0)candidates=names.getOrDefault(name.toLowerCase(Locale.ROOT),List.of());
        for(Path path:candidates){
            PreviewWork.checkpoint();
            try(var dir=new PinnedDirectory(path.getParent())){
                String leaf=path.getFileName().toString();
                var stamp=dir.find(leaf);
                if(stamp==null||!stamp.regular()||size>0&&stamp.size()!=size)continue;
                byte[] bytes=dir.read(leaf,stamp,Resolver.LIMIT);
                if(ManagedJars.hash(bytes,"SHA-512").equals(hash))return bytes;
            }catch(InterruptedIOException cancelled){throw cancelled;}
            catch(IOException|SecurityException unavailable){/* moved or unreadable, try another copy */}
        }
        return null;
    }
}
