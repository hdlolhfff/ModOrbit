import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Inventory contains preference text in memory only. Never include raw documents in logs.
final class SettingsInventory implements SettingsCopy.Snapshot {
    static final int LIMIT=2*1024*1024;
    final Target target;
    private final boolean preset,packImport;
    final FpsTransfer.Evidence evidence=new FpsTransfer.Evidence();
    private final Map<Path,Set<String>> baselineNames=new HashMap<>();
    private final Map<Path,String> pinnedJars=new HashMap<>();
    final Path game;
    final Map<Path,PinnedDirectory.Id> directories=new LinkedHashMap<>();
    final Map<Path,PinnedDirectory.Stamp> watched=new LinkedHashMap<>(); // null means absent
    final Map<String,String> files=new LinkedHashMap<>(),mods=new TreeMap<>();
    final Set<String> owned=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    final Set<String> unsupported=new TreeSet<>();
    private PinnedDirectory.Stamp modFolder;
    private final Map<Path,byte[]> metadata=new LinkedHashMap<>();
    private final Map<Path,PinnedDirectory.Stamp> listing=new LinkedHashMap<>();
    public String identity(){
        return SettingsIdentity.label(target)+"\nSettings directory  "+SettingsIdentity.display(game.toString())+
            (target.hotbarRoot()==null?"\nSHARED  Files belong to this directory. Last writer unknown. Cluster mods do not establish authorship.":"");
    }
    public Set<String> protectedFiles(){return Set.copyOf(owned);}
    public List<String> exclusions(){return List.copyOf(unsupported);}
    public SettingsRules.Profile profile(){return new SettingsRules.Profile(target.game(),Map.copyOf(mods),Map.copyOf(files),target.hotbarRoot()==null);}
    private PinnedDirectory.Id registryId;
    private List<String> registeredRow;
    private void registration()throws IOException{registration(false);}
    private void registration(boolean ownArchive)throws IOException{
        // Re-read only the selected registration. Never chase Java paths from launcher data.
        Path data=target.oneClientData();
        try(var root=pin(data);var clusters=pin(data.resolve(OneClient.CLUSTERS))){
            String leaf=target.root().getFileName().toString();
            // Creating our backup changes the root directory stamp. Its identity,
            // membership and individual watched files must still match.
            var child=ownArchive?clusters.find(leaf):observe(clusters,leaf);
            var folder=observe(root,OneClient.CLUSTERS);
            if(!clusters.names().contains(target.root().getFileName().toString())||child==null||child.type()!=0040000||folder==null||!folder.id().equals(clusters.id)||
               !directories.computeIfAbsent(target.root(),k->child.id()).equals(child.id()))throw drift();
            // WAL rotation and unrelated launcher commits may occur between preview
            // and confirmation. Pin the database identity, then re-read the selected
            // row and ownership from stable snapshots, including the current sidecars.
            var db=root.find(OneClient.DATABASE);
            regular(OneClient.DATABASE,db);
            if(db==null||registryId!=null&&!registryId.equals(db.id()))throw drift();
            registryId=db.id();
            Path config=OneClient.config();
            if(config==null)throw new IOException("Launcher configuration unavailable");
            Json settings=new Json(null);
            try(var cfg=pin(config)){
                var s=observe(cfg,"settings.json");
                if(s!=null){
                    regular("settings.json",s);
                    settings=registrationJson(cfg,"settings.json",s);
                }
            }
            if(settings.get("global_game_settings").value()!=null&&
               !(settings.get("global_game_settings").value() instanceof Map))
                throw new IOException("Invalid global launch configuration");
            String override=settings.str("data_dir");
            if(!data.equals(override.isBlank()?config:Path.of(override)))
                throw new IOException("Selected data root differs from pinned launcher configuration");
            var global=settings.get("global_game_settings");
            var rows=OneClient.registrationRows(data);
            SettingsIdentity.registration(target,rows,global,packImport);
            var selected=rows.stream().filter(row->target.clusterId().equals(row.getFirst())).findFirst()
                .orElseThrow(SettingsInventory::drift);
            if(registeredRow!=null&&!registeredRow.equals(selected))throw drift();
            registeredRow=List.copyOf(selected);
            root.require(OneClient.DATABASE,db);
            if(packImport)return; // No Fabric profile, JAR or mod configuration is used for a game-file import.
            String key=target.game()+"-"+target.build();
            try(var folderDir=pin(data.resolve("metadata/versions").resolve(key))){
                String name=key+".fabric.json";
                var s=observe(folderDir,name);
                regular(name,s);
                if(s==null||!folderDir.names().contains(name))throw new IOException("Missing exact pinned Fabric profile");
                var profile=registrationJson(folderDir,name,s);
                var loaders=profile.get("libraries").list().stream().map(lib->lib.str("name"))
                    .filter(lib->lib.startsWith("net.fabricmc:fabric-loader:")).toList();
                if(!key.equals(profile.str("id"))||!"release".equals(profile.str("type"))||
                   !"net.fabricmc.loader.impl.launch.knot.KnotClient".equals(profile.str("mainClass"))||
                   !loaders.equals(List.of("net.fabricmc:fabric-loader:"+target.build()))||
                   SettingsIdentity.overridesLocation(profile.get("arguments").toString()))
                    throw new IOException("Unverified Fabric profile or directory override");
            }
        }catch(RuntimeException invalid){throw new IOException("Ambiguous launcher registration",invalid);}
    }
    private Json registrationJson(PinnedDirectory dir,String name,PinnedDirectory.Stamp stamp)throws IOException{
        Path key=dir.path.resolve(name);
        byte[] bytes=dir.read(name,stamp,LIMIT);
        byte[] prior=metadata.putIfAbsent(key,bytes);
        if(prior!=null&&!Arrays.equals(bytes,prior))throw drift();
        Json value=Json.parse(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(),true);
        if(!(value.value() instanceof Map))throw new IOException("Invalid registration document");
        return value;
    }
    // The manual options editor and hotbar import retain the stricter policy.
    static void closed()throws IOException{
        OneClientSnapshot.requireClosed();
        requireGameClosed();
    }
    static void requireGameClosed()throws IOException{
        SettingsCopy.uninterrupted();
        try(var all=ProcessHandle.allProcesses()){
            String current=ProcessHandle.current().info().user().orElseThrow();
            for(var p:all.toList()){
                if(p.pid()==ProcessHandle.current().pid()||!p.isAlive())continue;
                var info=p.info();
                // A short-lived process may exit between enumeration and info().
                // Re-query it before failing a write. Keep blocking any live unknown.
                for(int retry=0;retry<3&&info.command().isEmpty()&&p.isAlive()&&
                        current.equals(info.user().orElse(File.separatorChar=='\\'?"":current));retry++){
                    java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
                    SettingsCopy.uninterrupted();
                    info=p.info();
                }
                String command=info.command().orElse("");
                if(command.isEmpty()&&current.equals(info.user().orElse(File.separatorChar=='\\'?"":current))){
                    if(!p.isAlive())continue;
                    throw new IOException("Unable to identify a same-user process ("+p.pid()+")");
                }
                if(SettingsIdentity.gameProcess(command,info.arguments().orElse(null)))
                    throw new IOException("Minecraft may be running (process "+p.pid()+"). Quit the game and wait for it to exit before continuing.");
            }
        }catch(RuntimeException e){throw new IOException("Cannot establish process state",e);}
    }
    static IOException drift(){return new IOException("Settings, instance, mods or directory changed. Preview again.");}
    private PinnedDirectory pin(Path p)throws IOException{
        var dir=new PinnedDirectory(p);
        if(!directories.computeIfAbsent(p,k->dir.id).equals(dir.id)){dir.close();throw drift();}
        return dir;
    }
    private PinnedDirectory.Stamp observe(PinnedDirectory d,String name)throws IOException{
        var stamp=d.find(name);
        Path p=d.path.resolve(name);
        if(watched.containsKey(p)&&!Objects.equals(stamp,watched.get(p)))throw drift();
        watched.put(p,stamp);
        return stamp;
    }
    static void regular(String name,PinnedDirectory.Stamp stamp)throws IOException{
        if(stamp!=null&&(!stamp.regular()||stamp.links()!=1))
            throw new IOException("Linked or invalid settings entry: "+name);
    }
    private static String read(PinnedDirectory d,String name,PinnedDirectory.Stamp stamp)throws IOException{
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(d.read(name,stamp,LIMIT))).toString();
    }
    private String metadata(PinnedDirectory dir,String name,PinnedDirectory.Stamp stamp,int limit)throws IOException{
        byte[] bytes=dir.read(name,stamp,limit);
        metadata.put(dir.path.resolve(name),bytes);
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
    private void overrides(PinnedDirectory root)throws IOException{
        var marker=observe(root,".oneclient");
        if(marker==null)return;
        if(marker.type()!=0040000)throw new IOException("Unsafe OneClient ownership directory");
        try(var dir=pin(root.path.resolve(".oneclient"))){
            String name="bundle_overrides.json";
            if(!marker.id().equals(dir.id))throw drift();
            var s=observe(dir,name);
            if(s==null)return;
            regular(name,s);
            owned.addAll(SettingsIdentity.ownership(metadata(dir,name,s,LIMIT)));
        }
    }
    private enum Scope { COPY, PRESET, GAME_ONLY, OWNERSHIP, PACK }
    static void checkPack(Target target,Path game,boolean options,boolean bar)throws IOException{
        var state=new SettingsInventory(target,(t,path)->path.equals(game),target.nonFabric()?Scope.PACK:Scope.OWNERSHIP);
        if(!game.equals(state.game))throw drift();
        for(String file:List.of(SettingsRules.OPTIONS,"hotbar.nbt")){
            if((file.equals(SettingsRules.OPTIONS)?options:bar)&&state.owned.contains(file))
                throw new IOException("This pack lists "+game.resolve(file)+" as a launcher-managed file, even when OneClient is closed.");
        }
    }
    static void checkNewOptions(Target t,Path confirmed)throws IOException{
        if(!PresetVersions.destination(t))throw drift();
        var state=new SettingsInventory(t,(cluster,path)->false,Scope.OWNERSHIP);
        if(!state.game.equals(confirmed)||state.owned.contains(SettingsRules.OPTIONS))
            throw new IOException("OneClient-managed options are protected.");
    }
    static void checkHotbar(Target t,Path confirmed)throws IOException{
        var state=new SettingsInventory(t,(cluster,path)->path.equals(confirmed),Scope.OWNERSHIP);
        if(!state.game.equals(confirmed)||state.owned.contains("hotbar.nbt"))
            throw new IOException("Hotbar is protected.");
    }
    SettingsInventory(Target t,SettingsCopy.SharedConsent consent)throws IOException{
        this(t,consent,Scope.COPY);
    }
    String profileFolder="config";
    boolean profileControls;
    private static final class ModReviewUnavailable extends IOException {
        ModReviewUnavailable(IOException issue){super(issue);}
    }
    String modWarning="";
    static SettingsInventory forPreset(Target t)throws IOException{
        return forPreset(t,null);
    }
    static SettingsInventory forPreset(Target t,Path confirmed)throws IOException{
        SettingsIdentity.eligible(t);
        if(!PresetVersions.destination(t)&&(confirmed==null||PresetVersions.id(t.game())<0))throw new IOException("Choose a supported dedicated Fabric instance.");
        try{return new SettingsInventory(t,(cluster,path)->path.equals(confirmed),Scope.PRESET);}
        catch(ModReviewUnavailable issue){
            // Discard the whole partial inventory. A new, game-only review has
            // no mod providers, so no mod setting or mirrored binding can pass.
            requireGameClosed();
            var gameOnly=new SettingsInventory(t,(cluster,path)->path.equals(confirmed),Scope.GAME_ONLY);
            gameOnly.modWarning="Game settings only. Could not verify mod files. "+issue.getCause().getMessage();
            return gameOnly;
        }
    }
    private SettingsInventory(Target t,SettingsCopy.SharedConsent consent,Scope scope)throws IOException{
        packImport=scope==Scope.PACK;
        SettingsIdentity.eligible(t,packImport);
        this.preset=scope==Scope.PRESET||scope==Scope.GAME_ONLY;
        target=t;
        registration();
        try(var root=pin(t.root())){
            var dedicated=observe(root,".dedicated_directory");
            var group=observe(root,".shared_group");
            regular(".dedicated_directory",dedicated);regular(".shared_group",group);
            if((dedicated!=null)!=(t.hotbarRoot()!=null)||dedicated!=null&&group!=null)throw drift();
            game=dedicated!=null?t.root():SettingsIdentity.shared(t.oneClientData(),group==null?null:
                metadata(root,".shared_group",group,4096));
            overrides(root);
        }
        try(var root=pin(game)){
            if(!game.equals(t.root())){
                if(!consent.confirm(t,game))throw new IOException("Shared directory review cancelled");
                requireGameClosed();
                root.current();
                verify();
                overrides(root);
            }
            // File ownership depends only on registration, game folder and
            // overrides. Unrelated JARs and settings may be unreadable.
            if(scope==Scope.OWNERSHIP||packImport){verify();return;}
            listing.put(game,root.current());
            var names=new HashSet<>(root.names());
            baselineNames.put(game,Set.copyOf(names));
            for(String name:names){
                if(name.startsWith("modorbit-settings-backup-"))
                    unsupported.add("SKIP  "+SettingsIdentity.display(name)+"  prior backup, recovery state unknown, unopened");
                else if(name.startsWith("options")&&!name.equals(SettingsRules.OPTIONS))
                    unsupported.add("UNSUPPORTED  "+SettingsIdentity.display(name)+"  unopened");
            }
            var options=observe(root,SettingsRules.OPTIONS);
            if(names.contains(SettingsRules.OPTIONS)!=(options!=null))throw drift();
            regular(SettingsRules.OPTIONS,options);
            if(options!=null)files.put(SettingsRules.OPTIONS,read(root,SettingsRules.OPTIONS,options));
            if(preset){
                if(owned.contains(SettingsRules.OPTIONS))
                    throw new IOException("OneClient-managed options are protected.");
                if(options==null)throw new IOException("No existing options.txt in the selected instance.");
                SettingsWrite.previous(root);
                if(scope==Scope.PRESET)try{presetFiles(root);}
                catch(IOException issue){throw new ModReviewUnavailable(issue);}
                catch(IllegalArgumentException invalid){
                    throw new ModReviewUnavailable(new IOException("Unrecognized mod metadata.",invalid));
                }
                verify();
                return;
            }
            var config=observe(root,"config");
            if(names.contains("config")!=(config!=null))throw drift();
            if(config!=null){
                if(config.type()!=0040000)throw new IOException("Redirected or invalid config directory");
                try(var dir=pin(game.resolve("config"))){
                    if(!config.id().equals(dir.id))throw drift();
                    listing.put(dir.path,dir.current());
                    var remaining=new TreeSet<>(dir.names());
                    baselineNames.put(dir.path,Set.copyOf(remaining));
                    for(String path:SettingsRules.files()){
                        if(!path.startsWith("config/"))continue;
                        String name=path.substring(7);
                        boolean exact=remaining.remove(name);
                        var stamp=observe(dir,name);
                        regular(name,stamp);
                        if(exact!=(stamp!=null))throw drift();
                        if(stamp!=null)files.put(path,read(dir,name,stamp));
                    }
                    // Unknown directories are never traversed, including profile and server data.
                    for(String name:remaining)
                        unsupported.add("UNSUPPORTED  config/"+SettingsIdentity.display(name)+"  unopened entry or subtree");
                }
            }
        }
        if(target.hotbarRoot()==null){
            unsupported.add("SKIP  Shared directory mod authorship cannot be established from cluster JARs.");
        }
        else scanMods();
        verify();
    }
    private PinnedDirectory child(PinnedDirectory parent,String name)throws IOException{
        var stamp=observe(parent,name);
        if(stamp==null)return null;
        if(stamp.type()!=0040000||!parent.names().contains(name))throw drift();
        var dir=pin(parent.path.resolve(name));
        if(!stamp.id().equals(dir.id)){dir.close();throw drift();}
        return dir;
    }
    private void presetDocuments(PinnedDirectory dir,List<String> names)throws IOException{
        if(dir==null)return;
        listing.put(dir.path,dir.current());
        var actual=Set.copyOf(dir.names());
        baselineNames.put(dir.path,actual);
        for(String leaf:names){
            var stamp=observe(dir,leaf);
            if(stamp==null)continue;
            regular(leaf,stamp);
            if(!actual.contains(leaf))throw drift();
            String path=game.relativize(dir.path.resolve(leaf)).toString().replace('\\','/');
            if(owned.contains(path)||owned.contains("config/"+leaf))continue;
            files.put(path,read(dir,leaf,stamp));
        }
    }
    private void presetFiles(PinnedDirectory root)throws IOException{
        try(var meta=child(root,"oneconfig")){
            if(meta!=null){
                var stamp=observe(meta,"profiles.json");
                regular("profiles.json",stamp);
                if(stamp!=null){
                    String raw=metadata(meta,"profiles.json",stamp,LIMIT);
                    try{
                        var profile=Json.parse(raw,true);
                        String active=profile.str("activeProfile");
                        if(!(profile.get("activeProfile").value() instanceof String))profileFolder=null;
                        else if(!active.isEmpty())profileFolder=PresetFiles.profileName(active)?"profiles/"+active:null;
                        profileControls="true".equals(profile.str("profileSpecificControls"));
                    }catch(RuntimeException unknown){profileFolder=null;}
                }
            }
        }
        try(var config=child(root,"config")){
            presetDocuments(config,PresetFiles.CONFIG);
            if("config".equals(profileFolder))presetDocuments(config,PresetFiles.POLY);
            else if(profileFolder!=null){
                try(var profiles=child(root,"profiles")){
                    if(profiles!=null)try(var active=child(profiles,profileFolder.substring(9))){
                        presetDocuments(active,PresetFiles.POLY);
                    }
                }
                if(!profileControls)presetDocuments(config,List.of(PresetFiles.MIRROR));
            }
        }
        if((files.size()>1||files.get(SettingsRules.OPTIONS).contains("key_key."))&&
            (target.hotbarRoot()==null||observe(root,"mods")!=null))scanMods();
    }
    private void scanMods()throws IOException{
        try(var root=pin(target.root());var dir=pin(target.mods())){
            var entry=observe(root,"mods");
            if(entry==null||!entry.id().equals(dir.id))throw drift();
            modFolder=dir.current();
            var manifest=observe(root,".oneclient-mods.json");
            regular(".oneclient-mods.json",manifest);
            ManagedJars managed=manifest==null?null:ManagedJars.open(target,target.mods());
            Set<String> seen=new HashSet<>(),folded=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for(String name:dir.names()){
                if(!name.toLowerCase(Locale.ROOT).endsWith(".jar")||name.startsWith("."))continue;
                if(!seen.add(name)||!folded.add(name))throw drift();
                var s=observe(dir,name);
                if(s==null)throw drift();
                byte[] data;
                Path observedJar=dir.path.resolve(name);
                if(s.link()){
                    if(managed==null)throw new IOException("Unverified linked mod");
                    var verified=managed.verify(dir,name,s,()->{});
                    data=verified.bytes();
                    Path packagePath=verified.destination();
                    observedJar=packagePath;
                    try(var provider=pin(packagePath.getParent())){
                        if(!verified.file().equals(observe(provider,name))||!provider.names().contains(name))throw drift();
                    }
                }else{
                    regular(name,s);
                    data=dir.read(name,s,Resolver.LIMIT);
                    if(managed!=null)managed.checkBytes(name,data);
                }
                var inspected=Installer.inspect(data);
                evidence.record(name,inspected,data);
                if((preset?Set.of("sodium","animatica","cull-fewer-leaves","polyplus","oneconfig","worldeditcui"):Set.of("sodium","sodium-extra")).contains(inspected.meta().str("id")))
                    pinnedJars.put(observedJar,ManagedJars.hash(data,"SHA-512"));
                for(var child:inspected.closure()){
                    for(String alias:Installer.identities(child))
                        if(child!=inspected.meta()||!alias.equals(child.str("id")))mods.put(alias,"");
                }
                var meta=inspected.meta();
                if(!Installer.client(meta))continue;
                String id=meta.str("id"),version=meta.str("version");
                Json requires=meta.get("depends");
                if(!version.matches("[a-zA-Z0-9.+_-]{1,100}")||
                   !Installer.accepts(requires.get("minecraft"),target.game())||
                   !Installer.accepts(requires.get("fabricloader"),target.build()))version="";
                mods.merge(id,version,(a,b)->"");
            }
            if(managed!=null)managed.recheck(seen);
        }
    }
    public void verify()throws IOException{verifyDuringWrite(Map.of(),Set.of());}
    void verifyDuringWrite(Map<Path,PinnedDirectory.Stamp> installed,Set<Path> archives)throws IOException{
        requireGameClosed();
        var added=new HashSet<String>();
        for(Path p:archives)if(game.equals(p.getParent()))added.add(p.getFileName().toString());
        boolean archive=!added.isEmpty();
        var changed=new HashSet<Path>();
        for(Path path:installed.keySet())if(path.startsWith(game)){
            String relative=game.relativize(path).toString().replace('\\','/');
            if(!files.containsKey(relative)||(preset ? !relative.equals(SettingsRules.OPTIONS)&&!PresetFiles.writable(relative)
                    : !relative.equals(FpsTransfer.DOC)))throw drift();
            changed.add(path.getParent());
        }
        registration(archive);
        for(var e:directories.entrySet())try(var dir=new PinnedDirectory(e.getKey())){
            if(!dir.id.equals(e.getValue()))throw drift();
            if(archive&&dir.path.equals(game)||changed.contains(dir.path)){
                var expectedNames=new HashSet<>(baselineNames.get(dir.path));
                if(dir.path.equals(game))expectedNames.addAll(added);
                if(!expectedNames.equals(new HashSet<>(dir.names())))throw drift();
            }else if(listing.containsKey(dir.path)&&!listing.get(dir.path).equals(dir.current()))throw drift();
            if(dir.path.equals(target.mods())&&!dir.current().equals(modFolder))throw drift();
            for(var item:watched.entrySet()){
                Path path=item.getKey();
                if(!path.getParent().equals(dir.path))continue;
                var expected=installed.getOrDefault(path,item.getValue());
                if(metadata.containsKey(path)&&!Arrays.equals(metadata.get(path),
                        dir.read(path.getFileName().toString(),expected,LIMIT)))throw drift();
                if(pinnedJars.containsKey(path)&&!pinnedJars.get(path).equals(ManagedJars.hash(
                    dir.read(path.getFileName().toString(),expected,Resolver.LIMIT),"SHA-512")))throw drift();
                var actual=dir.find(path.getFileName().toString());
                if(expected!=null&&expected.type()==0040000){
                    if(actual==null||!actual.id().equals(expected.id())||actual.type()!=0040000)throw drift();
                }else if(!Objects.equals(actual,expected))throw drift();
            }
        }
        // Re-read all unchanged documents, including the source and unchanged mirrors.
        for(var file:files.entrySet()){
            Path path=game.resolve(file.getKey());
            // SettingsWrite checks the exact replacement bytes and displaced original
            // before and after each exchange. Keep verifying all unchanged documents.
            if(installed.containsKey(path))continue;
            try(var dir=new PinnedDirectory(path.getParent())){
                if(!dir.id.equals(directories.get(path.getParent()))||
                   !file.getValue().equals(read(dir,path.getFileName().toString(),watched.get(path))))throw drift();
            }
        }
    }
}
