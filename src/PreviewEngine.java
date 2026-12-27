import java.io.*;
import java.util.*;
import java.util.function.Consumer;

// The actual staged bytes, open directory handles and ownership information
// stay together. The GUI receives only a summary of this specific plan.
final class PreviewEngine implements AutoCloseable {
    record Summary(int count,String details,Set<String> projects){}
    private final Consumer<String> log;
    private Installer plan;
    private InstallPreset preset;
    private Target target;
    PreviewEngine(Consumer<String> log){this.log=log;}
    Summary prepare(ModOrbit.Selection s,boolean updatesOnly)throws Exception{
        close();
        target=s.target();
        target.revalidate();
        if(updatesOnly){
            try(var updates=new ModUpdates(target,s.runtime(),log)){
                updates.parallelChecks(log);
                updates.preview();
                log.accept(updates.downloads.summary());
                log.accept("Preview only. Safe conditional replacement is unavailable.");
                return null;
            }
        }
        if(!s.previewIssue().isEmpty())throw new IOException(s.previewIssue());
        log.accept("Checking installed mods for "+s.game()+" / Fabric "+s.build()+" / Java "+s.runtime()+" / "+s.categories());
        Installer p=new Installer(target,s.game(),s.loader(),log);
        try(var workers=p.workers){
            p.parallelChecks(log);
            p.loaderVersion=s.build();p.javaVersion=s.runtime();
            if(p.favoritaTarget())log.accept(p.favoritaReport(p.existing.values()));
            if(target.oneClientData()!=null)p.bindOwnership(UpdateOwnership.preview(target));
            p.verifyGame();
            Map<String,String> labels=new HashMap<>();
            for(Json m:Resolver.selection(s.categories())){
                String id=Resolver.id(m);labels.put(id,m.str("name"));
                log.accept(m.str("category")+"  "+m.str("name")+"   "+id);p.add(id,"");
            }
            p.prepare();
            log.accept("Already installed   "+p.reused.size()+"\n"+p.downloads.summary());
            PreviewWork.checkpoint();
            p.failed.forEach((k,v)->log.accept("SKIP   "+labels.getOrDefault(k,k)+" ["+k+"]  "+v));
            p.reused.forEach(k->log.accept("PRESERVED   "+k+"   Identical verified active JAR"));
            p.files.forEach((k,f)->{if(!p.reused.contains(k))log.accept("STAGED  "+labels.getOrDefault(k,"dependency")+"  "+f.name()+"  "+f.version());});
            int count=p.files.size()-p.reused.size();
            log.accept("\nPREVIEW   "+count+" staged (runtime untested)   /   "+p.failed.size()+" skipped   /   "+p.mods);
            if(!target.installIssue().isBlank())log.accept(target.installIssue());
            preset=InstallPreset.preview(target,log);
            log.accept("ON INSTALL   "+preset.details());
            plan=p;
            return new Summary(count,preset.details(),Set.copyOf(p.files.keySet()));
        }catch(Exception|Error ex){p.close();throw ex;}
    }
    void install()throws Exception{
        if(plan==null||!target.installIssue().isBlank())throw new IOException("No installable preview. Preview again.");
        target.revalidate();
        preset.guard(target);
        plan.install();
        log.accept("Mod files verified. Checking built-in options and hotbar…");
        try{preset.apply(target,log);}
        catch(Exception failure){throw new IOException("Mod installation finished. Preset incomplete. "+ModOrbit.message(failure),failure);}
    }
    public void close()throws IOException{
        Installer old=plan;
        plan=null;preset=null;target=null;
        if(old!=null)old.close();
    }
}
