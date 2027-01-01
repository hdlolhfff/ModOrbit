import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// One atomic exchange per existing file. No automatic replay, rollback, cleanup or fallback.
final class SettingsWrite implements AutoCloseable {
    static final String PREFIX="modorbit-settings-backup-";
    record Edit(Path root,PinnedDirectory.Id rootId,String relative,PinnedDirectory.Id parentId,
                PinnedDirectory.Stamp before,String original,String replacement){
        Edit {
            if(!root.isAbsolute()||!root.equals(root.normalize())||(!SettingsRules.files().contains(relative)&&!PresetFiles.writable(relative))||
               before==null||!before.regular()||before.links()!=1||original.equals(replacement)||
               !UTF_8.newEncoder().canEncode(replacement)||replacement.getBytes(UTF_8).length>SettingsInventory.LIMIT)
                throw new IllegalArgumentException("Invalid settings edit");
        }
        Path path(){return root.resolve(relative);}
        String leaf(){return path().getFileName().toString();}
        public String toString(){return relative;}
    }
    record Result(List<Path> backups,List<Path> changed){}
    interface Guard {void verify(Map<Path,PinnedDirectory.Stamp> installed,Set<Path> archives)throws IOException;}
    interface Hook {void at(String phase,int index)throws IOException;}
    private static final class Item {
        final Edit edit;
        final int index;
        final PinnedDirectory parent,archive;
        PinnedDirectory.Stamp backup,candidate,displaced,installed;
        String backup(){return "original-"+index;}
        String slot(){return "exchange-"+index;}
        Item(Edit edit,int index,PinnedDirectory parent,PinnedDirectory archive){
            this.edit=edit;this.index=index;this.parent=parent;this.archive=archive;
        }
        void verify()throws IOException{
            boolean done=installed!=null;
            match(parent,edit.leaf(),done?installed:edit.before(),done?edit.replacement():edit.original());
            match(archive,backup(),backup,edit.original());
            match(archive,slot(),done?displaced:candidate,done?edit.original():edit.replacement());
        }
    }
    private final Map<Path,PinnedDirectory> opened=new LinkedHashMap<>(),archives=new LinkedHashMap<>();
    private final List<Item> items=new ArrayList<>();
    private final Map<Path,PinnedDirectory.Stamp> installed=new HashMap<>();
    private final Map<PinnedDirectory,PinnedDirectory.Stamp> plans=new HashMap<>();
    private final Guard guard;
    private final Hook hook;
    private String name;
    private String plan;
    private SettingsWrite(Guard guard,Hook hook){this.guard=guard;this.hook=hook;}
    private static void check(boolean ok,String reason)throws IOException{if(!ok)throw new IOException(reason);}
    static String contents(PinnedDirectory dir,String leaf,PinnedDirectory.Stamp stamp)throws IOException{
        check(stamp!=null&&stamp.regular()&&stamp.links()==1&&dir.names().contains(leaf),"Missing, linked or ambiguous "+leaf);
        return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(dir.read(leaf,stamp,SettingsInventory.LIMIT))).toString();
    }
    private static void match(PinnedDirectory dir,String leaf,PinnedDirectory.Stamp stamp,String text)throws IOException{
        check(text.equals(contents(dir,leaf,stamp)),"Content drift in "+leaf);
    }
    private static String hash(String text)throws IOException{return ManagedJars.hash(text.getBytes(UTF_8),"SHA-512");}
    private PinnedDirectory pin(Path path,PinnedDirectory.Id id)throws IOException{
        var dir=opened.get(path);
        if(dir==null){dir=new PinnedDirectory(path);opened.put(path,dir);}
        check(dir.id.equals(id),"Directory identity changed "+path);
        dir.current();
        return dir;
    }
    // A completed receipt is historical. Missing or inconsistent receipts block reuse.
    static void previous(PinnedDirectory root)throws IOException{
        LegacySettingsBackup.requireIdle(root);
        for(String entry:root.names()){
            if(!entry.toLowerCase(Locale.ROOT).startsWith(PREFIX))continue;
            boolean legacy=LegacySettingsBackup.named(entry);
            try(var old=new PinnedDirectory(root.path.resolve(entry))){
                if(legacy){
                    check(old.id.device()==root.id.device(),"Unexpected backup volume");
                    LegacySettingsBackup.verify(old);
                    continue;
                }
                old.privateArchive();
                var plan=contents(old,"PLAN",old.find("PLAN"));
                check(plan.startsWith(entry+"\n")&&contents(old,"COMPLETE",old.find("COMPLETE")).equals(hash(plan)+"\n"),
                    "Incomplete receipt");
            }catch(IOException e){
                String review=legacy?"recovery.txt and originals":"PLAN and COMPLETE";
                throw new IOException("Unresolved archive "+entry+"\n"+e.getMessage()+
                    "\nKeep all files and review "+review+" before retrying.\n"+root.path.resolve(entry),e);
            }
        }
    }
    private Set<Path> archivePaths(){
        var paths=new HashSet<Path>();
        for(var d:archives.values())paths.add(d.path);
        return Set.copyOf(paths);
    }
    private void validate()throws IOException{
        SettingsCopy.uninterrupted();
        guard.verify(Map.copyOf(installed),archivePaths());
        for(var dir:archives.values()){
            dir.privateArchive();
            match(dir,"PLAN",plans.get(dir),plan);
        }
        for(var item:items)item.verify();
        SettingsCopy.uninterrupted();
    }
    private Result run(List<Edit> edits)throws IOException{
        check(!edits.isEmpty(),"No supported changes");
        var roots=new TreeMap<Path,PinnedDirectory.Id>();
        var seen=new HashSet<Path>();
        var identities=new HashSet<PinnedDirectory.Id>();
        for(var e:edits){
            check(seen.add(e.path())&&identities.add(e.before().id()),"Repeated physical settings file");
            check(roots.computeIfAbsent(e.root(),p->e.rootId()).equals(e.rootId()),"Conflicting target identity");
        }
        for(var e:roots.entrySet()){
            var root=pin(e.getKey(),e.getValue());
            root.lockSettings();
            previous(root);
        }
        guard.verify(Map.of(),Set.of());
        for(var e:edits){
            var parent=pin(e.path().getParent(),e.parentId());
            check(parent.id.device()==e.rootId().device(),"Mounted config directory refused");
            match(parent,e.leaf(),e.before(),e.original());
        }
        SettingsCopy.uninterrupted();
        name=PREFIX+UUID.randomUUID();
        for(Path root:roots.keySet()){
            var archive=opened.get(root).createArchive(name);
            archives.put(root,archive);
            opened.put(archive.path,archive);
        }
        var manifest=new StringBuilder(name+"\nSHA-512. original-N is the independent backup. "+
            "exchange-N holds the proposed file before swap and the displaced file afterwards.\n");
        for(var e:edits){
            var item=new Item(e,items.size(),opened.get(e.path().getParent()),archives.get(e.root()));
            items.add(item);
            manifest.append(item.index).append("  ").append(SettingsIdentity.display(e.path().toString()))
                .append("\n  before ").append(hash(e.original())).append("  ").append(e.before().id())
                .append("\n  proposed ").append(hash(e.replacement())).append('\n');
        }
        plan=manifest.toString();
        check(plan.getBytes(UTF_8).length<=SettingsInventory.LIMIT,"Batch manifest too large");
        for(var d:archives.values())plans.put(d,d.createProtected("PLAN",plan.getBytes(UTF_8)));
        for(var item:items){
            SettingsCopy.uninterrupted();
            var e=item.edit;
            match(item.parent,e.leaf(),e.before(),e.original());
            item.backup=item.archive.createProtected(item.backup(),e.original().getBytes(UTF_8));
            hook.at("backup",item.index);
            item.candidate=item.archive.createProtected(item.slot(),e.replacement().getBytes(UTF_8));
            item.verify();
        }
        validate();
        for(var item:items){
            var e=item.edit;
            item.archive.createProtected("intent-"+item.index,(hash(plan)+"\n").getBytes(UTF_8));
            hook.at("intent",item.index);
            validate();
            item.parent.exchange(e.leaf(),e.before(),item.archive,item.slot(),item.candidate,()->hook.at("gap",item.index));
            hook.at("swapped",item.index);
            item.parent.syncDirectory();
            item.archive.syncDirectory();
            opened.get(e.root()).syncDirectory();
            item.displaced=item.archive.find(item.slot());
            item.installed=item.parent.find(e.leaf());
            check(item.displaced!=null&&item.installed!=null,"Name missing after swap. Inspect both locations");
            item.archive.fence(item.slot(),item.displaced);
            item.parent.fence(e.leaf(),item.installed);
            check(item.installed.id().equals(item.candidate.id())&&item.displaced.id().equals(e.before().id()),
                "Concurrent replacement at "+e.path()+". Inspect both live and "+item.archive.path.resolve(item.slot()));
            item.verify();
            installed.put(e.path(),item.installed);
            hook.at("verified",item.index);
            validate();
        }
        hook.at("before-complete",-1);
        validate();
        for(var d:archives.values())d.createProtected("COMPLETE",(hash(plan)+"\n").getBytes(UTF_8));
        validate();
        return new Result(items.stream().map(i->i.archive.path.resolve(i.backup())).toList(),
            items.stream().map(i->i.edit.path()).toList());
    }
    static Result apply(List<Edit> edits,Guard guard,Hook hook)throws IOException{
        var batch=new SettingsWrite(guard,hook);
        try(batch){return batch.run(List.copyOf(edits));}
        catch(IOException|RuntimeException failure){
            String context=batch.name==null?"":batch.archives.isEmpty()?"\nCheck for "+batch.name:
                "\nSome files may already have changed. Preserve "+batch.archivePaths()+
                ". Inspect PLAN, original-N, exchange-N and live files before retrying.";
            throw new IOException("Settings stopped. "+failure.getMessage()+context,failure);
        }
    }
    public void close()throws IOException{
        IOException problem=null;
        for(var d:new ArrayList<>(opened.values()).reversed())try{d.close();}
        catch(IOException e){if(problem==null)problem=e;else problem.addSuppressed(e);}
        if(problem!=null)throw problem;
    }
}
