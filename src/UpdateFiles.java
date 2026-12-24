import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

final class UpdateFiles {
    record Replacement(String name, String original, Path staged, String replacement) {}
    @FunctionalInterface interface Check { void run() throws IOException; }
    @FunctionalInterface interface Swap { void move(Path source, Path destination)throws IOException; }

    static String hash(Path path,String algorithm)throws IOException{
        MessageDigest digest;
        try{digest=MessageDigest.getInstance(algorithm);}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
        try(var in=Files.newInputStream(path,NOFOLLOW_LINKS)){
            byte[] buffer=new byte[65536];
            for(int count;(count=in.read(buffer))!=-1;)digest.update(buffer,0,count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static void requireHash(Path file,String expected)throws IOException{
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS)||!hash(file,"SHA-512").equals(expected))
            throw new IOException("File changed since preview: "+file);
    }

    static void atomicSwap(Path source,Path destination)throws IOException{
        Files.move(source,destination,ATOMIC_MOVE,REPLACE_EXISTING);
    }

    static Path apply(Path mods,List<Replacement> replacements,Check recheck,Consumer<String> report,Swap swap)
        throws IOException{
        return apply(mods,mods.getParent(),".modorbit-update.lock","modorbit-backup-","JARs",
            replacements,recheck,report,swap);
    }

    static Path applySettings(Path game,List<Replacement> replacements,Check recheck,Consumer<String> report,Swap swap)
        throws IOException{
        return apply(game,game,".modorbit-settings.lock","modorbit-settings-backup-","game files",
            replacements,recheck,report,swap);
    }

    static void checkOriginal(Path path,String expected)throws IOException{
        if(expected!=null){
            requireHash(path,expected);
            if(!ModEntry.singleLink(path))throw new IOException("Refusing to replace a shared or linked file: "+path);
        }
        else if(!Files.notExists(path,NOFOLLOW_LINKS))throw new IOException("File appeared since preview: "+path);
    }

    private static Path apply(Path destination,Path backupRoot,String lockName,String prefix,String label,
        List<Replacement> replacements,Check recheck,Consumer<String> report,Swap swap)throws IOException{
        if(replacements.isEmpty())throw new IOException("There are no verified changes to apply.");
        recheck.run();
        Path lock=backupRoot.resolve(lockName);
        Files.createFile(lock);
        try{
            recheck.run();
            // Make verified, independent copies of every original before replacing any file.
            Path backup=Files.createTempDirectory(backupRoot,prefix);
            Path originals=Files.createDirectory(backup.resolve("originals"));
            Path incoming=Files.createDirectory(backup.resolve("pending"));
            report.accept("Backup: "+backup);
            List<String> journal=new ArrayList<>();
            for(Replacement r:replacements){
                Path live=destination.resolve(r.name());
                checkOriginal(live,r.original());
                requireHash(r.staged(),r.replacement());
                if(r.original()!=null){
                    Path saved=Files.copy(live,originals.resolve(r.name()),NOFOLLOW_LINKS);
                    requireHash(saved,r.original());
                }
                Path next=Files.copy(r.staged(),incoming.resolve(r.name()),NOFOLLOW_LINKS);
                requireHash(next,r.replacement());
                journal.add(Objects.toString(r.original(),"ABSENT")+"  "+r.replacement()+"  "+r.name());
            }
            Files.write(backup.resolve("recovery.txt"),journal,StandardOpenOption.CREATE_NEW,StandardOpenOption.SYNC);
            recheck.run();

            List<Replacement> applied=new ArrayList<>();
            try{
                for(Replacement r:replacements){
                    Target.validateDirectory(destination,"Destination");
                    Path live=destination.resolve(r.name());
                    checkOriginal(live,r.original());
                    if(r.original()==null)Files.createLink(live,incoming.resolve(r.name()));
                    else swap.move(incoming.resolve(r.name()),live);
                    applied.add(r);
                    requireHash(live,r.replacement());
                }
            }catch(IOException | RuntimeException failure){
                boolean restored=true;
                for(Replacement r:applied.reversed()){
                    try{
                        Target.validateDirectory(destination,"Destination");
                        Path live=destination.resolve(r.name());
                        requireHash(live,r.replacement());
                        if(r.original()!=null&&!ModEntry.singleLink(live))throw new IOException("Refusing to restore over shared file "+live);
                        if(r.original()==null)Files.delete(live);
                        else{
                            Path saved=originals.resolve(r.name());
                            requireHash(saved,r.original());
                            Path undo=Files.copy(saved,incoming.resolve(r.name()),NOFOLLOW_LINKS);
                            atomicSwap(undo,live);
                            requireHash(live,r.original());
                        }
                    }catch(IOException | RuntimeException rollback){
                        restored=false;
                        failure.addSuppressed(rollback);
                        report.accept("RESTORE NEEDED  "+r.name()+"  "+rollback);
                    }
                }
                throw new IOException((restored?"Update failed. Applied replacements were rolled back. ":
                    "Update failed and some files could not be restored automatically. ")+
                    failure.getMessage()+" Backup: "+backup,failure);
            }
            report.accept("Installed "+applied.size()+" "+label+". Backup: "+originals);
            try{
                for(Replacement r:replacements)Files.deleteIfExists(incoming.resolve(r.name()));
                Files.delete(incoming);
            }
            catch(IOException ex){report.accept("Could not remove the empty staging folder "+incoming);}
            return backup;
        }finally{
            try{Files.delete(lock);}
            catch(IOException ex){report.accept("Could not clear the update lock "+lock+" ("+ex.getMessage()+")");}
        }
    }
}
