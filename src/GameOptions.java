import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

record GameOptions(Path path, String original) {
    static Path destination(Target target) throws IOException {
        Path dir;
        if (target == null) {
            Path data=OneClient.defaultData();
            if(data==null || !OneClient.isData(data))
                throw new IOException("Select an instance or locate OneClient with Browse.");
            dir=data.toRealPath().resolve(".minecraft");
        } else {
            target.revalidate();
            dir=target.hotbarRoot()!=null ? target.hotbarRoot() : UpdateOwnership.sharedDir(target);
        }
        if(!dir.toRealPath().equals(dir))throw new IOException("Game folder is redirected.");
        return dir.resolve("options.txt");
    }

    static String read(Path file)throws IOException{
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS)||!file.toRealPath().equals(file.toAbsolutePath().normalize()))
            throw new IOException("Expected an existing, unlinked options file. Launch and close Minecraft first.\n"+file);
        if(Files.size(file)>2*1024*1024)throw new IOException("Options file is too large.");
        return Files.readString(file);
    }

    static GameOptions open(Path file)throws IOException{
        String data=read(file);
        if(!values(data).containsKey("version"))throw new IOException("Missing Minecraft options version.");
        return new GameOptions(file,data);
    }

    static Map<String,String> values(String text)throws IOException{
        Map<String,String> result=new LinkedHashMap<>();
        for(String line:text.lines().toList()){
            if(line.isBlank())continue;
            int colon=line.indexOf(':');
            if(colon<=0||line.indexOf('\0')>=0)throw new IOException("Expected one setting per line in key:value format.");
            result.put(line.substring(0,colon),line.substring(colon+1));
        }
        return result;
    }

    // Imports leave display, audio, backend and OS-specific preferences on this machine.
    static final Set<String> local=Set.of("version","soundDevice","fullscreenResolution","overrideWidth",
        "overrideHeight","preferredGraphicsBackend","preferDXGIPresent","macFullscreenMenuVisibility",
        "exclusiveFullscreen","rawMouseInput");
    record Change(String contents,String summary){}
    Change merge(String edited,boolean importing)throws IOException{
        var before=values(original);
        var input=values(edited);
        if(!importing&&!before.keySet().equals(input.keySet()))
            throw new IOException("Edit values only. Keep all existing setting names.");
        if(!importing&&!Objects.equals(before.get("version"),input.get("version")))
            throw new IOException("Keep the current Minecraft options version.");
        String sep=original.contains("\r\n")?"\r\n":"\n";
        StringJoiner result=new StringJoiner(sep);
        StringBuilder summary=new StringBuilder();
        for(String line:original.lines().toList()){
            int colon=line.indexOf(':');
            if(colon>0){
                String key=line.substring(0,colon);
                String value=input.get(key);
                if(value!=null&&(!importing||!local.contains(key))&&!before.get(key).equals(value)){
                    if(!line.substring(colon+1).equals(value))
                        summary.append(key).append("   ").append(line.substring(colon+1)).append("  →  ").append(value).append('\n');
                    line=key+":"+value;
                }
            }
            result.add(line);
        }
        String content=result.toString()+(original.endsWith("\n")?sep:"");
        return new Change(content,summary.toString());
    }

    Path save(Change change)throws IOException{
        if(!original.equals(read(path)))throw new IOException("Options changed. Reopen the editor.");
        Path temp=Files.createTempFile(path.getParent(),".modorbit-",".tmp");
        try{
            Files.writeString(temp,change.contents());
            Path backup=path.resolveSibling("options-"+UUID.randomUUID()+".bak");
            Files.writeString(backup,original,StandardOpenOption.CREATE_NEW);
            if(!original.equals(read(path)))throw new IOException("Options changed. Reopen the editor.");
            Files.move(temp,path,ATOMIC_MOVE,REPLACE_EXISTING);
            return backup;
        }finally{Files.deleteIfExists(temp);}
    }
}
