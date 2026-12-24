import java.io.*;
import java.nio.file.*;
import java.net.HttpURLConnection;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

class ModUpdates extends Resolver implements AutoCloseable {
    private static final Set<String> EXCLUDED_MOD_IDS=Set.of(
        "baritone","baritone-meteor","baritone_controller","baritone-controller",
        "meteor-client","meteor_client","meteor-rejects","meteor-plus","meteorplus");
    private record Installed(String name,String hash,Installer.Mod mod,Json source) {
        String project(){return source.str("project_id");}
    }
    record Change(UpdateFiles.Replacement file,String from,String to,String upstream,Installer.Mod mod,Json source){}
    final Target target;
    final Path mods,stage;
    final String javaVersion;
    final Consumer<String> report;
    final List<Change> changes=new ArrayList<>();
    private record Entry(String hash, ModEntry.State active, ModEntry.Stamp stamp) {}
    private Map<String,Entry> snapshot;
    private UpdateOwnership ownership;

    ModUpdates(Target target,String javaVersion,Consumer<String> report)throws IOException{
        super(target.game(),target.loader());
        this.target=target;
        this.mods=target.mods();
        this.javaVersion=javaVersion;
        this.report=report;
        this.stage=Files.createTempDirectory("modorbit-updates-");
    }

    void preview()throws IOException{
        validateTarget();
        verifyGame();
        prepare(UpdateOwnership.read(target));
        recheck();
    }

    private void validateTarget()throws IOException{
        target.revalidate();
        if(target.oneClientData()==null||!target.installIssue().isBlank())
            throw skip(target.oneClientData()==null?"Select an initialized, supported OneClient cluster.":target.installIssue());
        if(!javaVersion.matches("[0-9]+([.][0-9]+)*([+-].*)?"))throw skip("Specify the target's game Java version.");
        Target.validateMods(mods);
    }

    void prepare(UpdateOwnership owner)throws IOException{
        ownership=owner;
        List<Installed> installed=new ArrayList<>();
        snapshot=snapshot(installed);
        if(snapshot.values().stream().noneMatch(e->e.active()!=null && !e.active().location().protectedEntry())){
            report.accept("No independently replaceable active JARs. Linked mods stay under launcher control.");
            return;
        }
        List<String> hashes=installed.stream().filter(i->Installer.client(i.mod().meta())).map(Installed::hash).toList();
        var sources=lookup(hashes.stream().distinct().toList());
        List<Installed> identified=installed.stream().map(old->
            new Installed(old.name(),old.hash(),old.mod(),source(sources,old.hash()))).toList();
        for(Installed old:identified){
            try{
                Change change=propose(old,identified);
                if(change!=null)changes.add(change);
            }catch(IOException | RuntimeException ex){
                report.accept("SKIP  "+old.name()+"  "+ex.getMessage());
            }
        }
        validatePlan(identified);
        for(Change change:changes)report.accept("UPDATE  "+change.file().name()+"  "+change.from()+" → "+change.to()+
            "  (verified "+change.upstream()+"; replaces the current filename)");
        report.accept("\nUPDATE PREVIEW  "+changes.size()+" replacement(s) in "+mods);
    }

    private Map<String,Entry> snapshot(List<Installed> installed)throws IOException{
        Map<String,Entry> state=new TreeMap<>();
        Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Target.validateMods(mods);
        if(Files.notExists(mods,NOFOLLOW_LINKS))return state;
        try(var stream=Files.list(mods)){
            for(Path path:stream.sorted().toList()){
                String name=path.getFileName().toString();
                String lower=name.toLowerCase(Locale.ROOT);
                if(!lower.endsWith(".jar")&&!lower.endsWith(".jar.disabled"))continue;
                if(!names.add(name))throw skip("Ambiguous JAR filenames: "+name);
                if(lower.endsWith(".disabled")){
                    var attrs=ModEntry.attrs(path);
                    String hash=attrs.isRegularFile()?UpdateFiles.hash(path,"SHA-512"):"";
                    state.put(name,new Entry(hash,null,new ModEntry.Stamp(attrs)));
                    if(installed!=null)report.accept("DISABLED  "+name);
                    continue;
                }
                var read=ModEntry.read(path,target.oneClientData(),loader,game,installed!=null);
                var active=read.state();
                state.put(name,new Entry(active.hash(),active,active.location().entry()));
                if(installed!=null){
                    installed.add(new Installed(name,active.hash(),read.mod(),new Json(null)));
                    if(active.location().protectedEntry())report.accept("READ ONLY  "+name+"  (linked or shared)");
                }
            }
        }
        return state;
    }

    Map<String,Json> lookup(List<String> hashes)throws IOException{
        Map<String,Json> result=new HashMap<>();
        for(int start=0;start<hashes.size();start+=50){
            List<String> batch=hashes.subList(start,Math.min(start+50,hashes.size()));
            var request=(HttpURLConnection)connection(MR+"version_files");
            request.setRequestMethod("POST");
            request.setDoOutput(true);
            request.setRequestProperty("Content-Type","application/json");
            String body="{\"algorithm\":\"sha512\",\"hashes\":[\""+String.join("\",\"",batch)+"\"]}";
            try(var out=request.getOutputStream()){out.write(body.getBytes(UTF_8));}
            Json response=Json.parse(new String(readResponse(request,24000000),UTF_8));
            if(!(response.value() instanceof Map))throw skip("Invalid Modrinth hash response");
            for(String hash:batch)result.put(hash,response.get(hash));
        }
        return result;
    }

    private static Json source(Map<String,Json> sources,String hash){
        Json result=sources.getOrDefault(hash,new Json(null));
        return result.get("files").list().stream().filter(f->hash.equals(f.get("hashes").str("sha512"))).count()==1
            &&result.str("project_id").matches("[a-zA-Z0-9_-]+")&&result.str("id").matches("[a-zA-Z0-9_-]+")
            ?result:new Json(null);
    }

    private Change propose(Installed old,List<Installed> installed)throws IOException{
        if(snapshot.get(old.name()).active().location().protectedEntry())return null;
        if(!Installer.client(old.mod().meta()))throw skip("Server-only mod.");
        String restriction=ownership.restriction(old.name(),mods.resolve(old.name()),old.project());
        if(!restriction.isEmpty())throw skip(restriction);
        Installer.requireAllowedMod(old.mod());
        if(!Collections.disjoint(old.mod().ids(),EXCLUDED_MOD_IDS))
            throw skip("Excluded project.");
        if(old.project().isBlank())throw skip("Unknown source; Modrinth did not verify this installed JAR.");
        requireAllowedProject(old.project());
        if(installed.stream().filter(other->other.project().equals(old.project())).count()!=1||
            installed.stream().anyMatch(other->other!=old&&Installer.overlap(old.mod(),other.mod())))
            throw skip("Ambiguous project or an installed duplicate mod ID.");
        if(!compatible(old.source()))throw skip("The installed release does not declare this Minecraft version and loader.");
        String oldVersion=old.mod().meta().str("version");
        Versions current;
        try{current=Versions.parse(oldVersion);}
        catch(IllegalArgumentException ex){throw skip("Cannot compare installed Fabric version "+oldVersion+".");}
        Instant published=date(old.source());
        if(published.equals(Instant.MIN))throw skip("Installed release has no valid publication time.");
        Json versions=Json.parse(read(MR+"project/"+valid(old.project())+"/version"));
        if(!(versions.value() instanceof List))throw skip("Invalid Modrinth release list.");
        var matching=versions.list().stream().filter(v->old.project().equals(v.str("project_id"))).toList();
        var sameFile=matching.stream().filter(v->v.get("files").list().stream()
            .anyMatch(f->old.hash().equals(f.get("hashes").str("sha512")))).toList();
        if(sameFile.size()!=1||!old.source().str("id").equals(sameFile.getFirst().str("id")))
            throw skip("Installed hash does not identify exactly one version of this project.");

        var later=matching.stream().filter(v->date(v).isAfter(published)).toList();
        var eligible=later.stream().filter(v->compatible(v)&&v.str("version_type").equals("release"))
            .sorted(Comparator.comparing(ModUpdates::date).reversed()).toList();
        if(eligible.isEmpty()){
            report.accept((later.isEmpty()?"CURRENT  ":"SKIP  ")+old.name()+(later.isEmpty()?
                "  No newer published version.":"  No newer stable release for "+game+" / "+loader+"."));
            return null;
        }
        if(eligible.size()>1&&date(eligible.get(0)).equals(date(eligible.get(1))))
            throw skip("Multiple newer releases share the latest publication time.");
        String reason="No verified newer release.";
        for(Json version:eligible.stream().limit(5).toList()){
            var files=version.get("files").list();
            var jars=files.stream().filter(f->f.str("filename").endsWith(".jar")&&f.str("file_type").isBlank())
                .filter(f->f.str("primary").equals("true")||files.size()==1).toList();
            if(jars.size()!=1){reason="Release has no unambiguous primary mod JAR.";continue;}
            Json jar=jars.getFirst();
            String hash=jar.get("hashes").str("sha512");
            if(!hash.matches("[0-9a-f]{128}")||snapshot.values().stream().anyMatch(e->e.hash().equals(hash))){
                reason="Replacement has an invalid digest or its bytes are already present in the cluster.";
                continue;
            }
            try{requireAllowedRequirements(dependencies(version).required());}
            catch(IOException ex){reason=ex.getMessage();continue;}
            byte[] data=downloadArtifact(version.str("project_id"),version.str("id"),jar.str("url"));
            if(!verified(data,hash))throw skip("Download SHA-512 mismatch.");
            Path staged=Files.createTempFile(stage,"candidate-",".jar");
            Files.write(staged,data);
            try{
                Installer.Mod candidate=Installer.inspect(staged,loader,game);
                Installer.requireAllowedMod(candidate);
                String next=candidate.meta().str("version");
                if(!Installer.client(candidate.meta())||!old.mod().ids().equals(candidate.ids()))
                    throw skip("Replacement changes the original mod ID or client environment.");
                if(Versions.parse(next).compareTo(current)<=0)
                    throw skip("Replacement manifest does not declare a strictly newer version.");
                var runtime=runtimeProviders();
                if(Installer.incompatible(candidate,runtime)||!missingRuntimeMods(candidate,runtime,true).isBlank())
                    throw skip("Replacement rejects the selected Minecraft, mod loader or Java version.");
                return new Change(new UpdateFiles.Replacement(old.name(),old.hash(),staged,hash),
                    oldVersion,next,jar.str("filename"),candidate,version);
            }catch(IOException | RuntimeException ex){
                Files.deleteIfExists(staged);
                reason=ex.getMessage();
            }
        }
        throw skip(reason);
    }

    boolean compatible(Json v){return v.get("game_versions").has(game)&&v.get("loaders").has(loader);}

    private static Instant date(Json version){
        try{return Instant.parse(version.str("date_published"));}
        catch(RuntimeException ex){return Instant.MIN;}
    }


    private static boolean verified(byte[] data,String hash)throws IOException{
        if(data==null||data.length>LIMIT)return false;
        try{return Installer.digest(data,128).equals(hash);}
        catch(Exception ex){throw new IOException("Cannot verify candidate digest",ex);}
    }

    private Map<String,Set<String>> runtimeProviders(){
        return Installer.runtimeProviders(game,loader,target.build(),javaVersion,target.languageBuild());
    }

    private void validatePlan(List<Installed> installed)throws IOException{
        Map<String,Set<String>> originalProviders=runtimeProviders();
        for(Installed old:installed)if(Installer.client(old.mod().meta()))Installer.provide(originalProviders,old.mod());
        boolean removed;
        do{
            removed=false;
            Map<String,Change> byName=new HashMap<>();
            for(Change change:changes)byName.put(change.file().name(),change);
            List<Installed> effective=installed.stream().map(old->{
                Change change=byName.get(old.name());
                return change==null?old:new Installed(old.name(),change.file().replacement(),change.mod(),change.source());
            }).toList();
            Map<String,Set<String>> providers=runtimeProviders();
            for(Installed mod:effective)if(Installer.client(mod.mod().meta()))Installer.provide(providers,mod.mod());
            for(Change change:List.copyOf(changes)){
                String problem=validateChange(change,installed,effective,originalProviders,providers);
                if(!problem.isBlank()){
                    report.accept("SKIP  "+change.file().name()+"  "+problem);
                    Files.deleteIfExists(change.file().staged());
                    changes.remove(change);
                    removed=true;
                }
            }
        }while(removed&&!changes.isEmpty());
    }

    private String validateChange(Change change,List<Installed> original,List<Installed> effective,
                                  Map<String,Set<String>> before,Map<String,Set<String>> after){
        String problem=missingRuntimeMods(change.mod(),after,false);
        if(!problem.isBlank())return problem;
        try{
            problem=missingUpstream(change.source(),effective,"");
            if(!problem.isBlank())return problem;
            int ownIndex=0;
            while(!original.get(ownIndex).name().equals(change.file().name()))ownIndex++;
            Installed previous=original.get(ownIndex);
            Set<String> affected=new HashSet<>(claims(previous.mod()));
            affected.addAll(claims(change.mod()));
            for(Installed other:effective){
                if(other.name().equals(previous.name()))continue;
                if(!Installer.client(other.mod().meta()))continue;
                Set<String> oldOverlap=claims(previous.mod());
                oldOverlap.retainAll(claims(other.mod()));
                Set<String> newOverlap=claims(change.mod());
                newOverlap.retainAll(claims(other.mod()));
                newOverlap.removeAll(oldOverlap);
                if(!newOverlap.isEmpty()||Installer.overlap(change.mod(),other.mod())||
                    Installer.breaks(change.mod(),other.mod())||Installer.breaks(other.mod(),change.mod()))
                    return "Duplicate mod ID or conflict with "+other.name()+".";
                for(Json meta:other.mod().closure())for(String field:List.of("depends","optionalDepends"))for(String id:meta.get(field).keys()){
                    if(!affected.contains(id)||Objects.equals(before.get(id),after.get(id)))continue;
                    var offered=after.getOrDefault(id,Set.of());
                    if(field.equals("optionalDepends")&&offered.isEmpty())continue;
                    if(!satisfies(meta.get(field).get(id),offered))
                        return other.name()+" requires "+id+" "+meta.get(field).get(id)+".";
                }
                if(!other.project().isBlank()){
                    problem=missingUpstream(other.source(),effective,previous.project());
                    if(!problem.isBlank())return other.name()+"  "+problem;
                }
            }
        }catch(IOException | RuntimeException ex){return "Could not verify update dependencies: "+ex.getMessage();}
        return "";
    }

    private static Set<String> claims(Installer.Mod mod){
        Set<String> ids=new HashSet<>();
        for(Json meta:mod.closure())ids.addAll(Installer.identities(meta));
        return ids;
    }

    private static boolean satisfies(Json rule,Set<String> versions){
        return !versions.isEmpty()&&versions.stream().allMatch(v->Installer.accepts(rule,v));
    }

    private static String missingRuntimeMods(Installer.Mod mod,Map<String,Set<String>> providers,boolean runtimeOnly){
        for(Json meta:mod.closure()){
            String problem=Installer.dependencyProblem(meta,providers,runtimeOnly);
            if(!problem.isBlank())return problem;
        }
        return "";
    }

    private String missingUpstream(Json version,List<Installed> effective,String project)throws IOException{
        Dependencies deps=dependencies(version);
        for(Need need:deps.required()){
            if(!project.isEmpty()&&!project.equals(need.id()))continue;
            var matches=effective.stream().filter(mod->mod.project().equals(need.id())).toList();
            if(matches.size()!=1||!matches(need,matches.getFirst()))
                return "Requires installed Modrinth project "+need.id()+" "+need.pin()+".";
        }
        for(Need need:deps.incompatible()){
            if(!project.isEmpty()&&!project.equals(need.id()))continue;
            if(effective.stream().anyMatch(mod->matches(need,mod)))
                return "Incompatible with installed Modrinth project "+need.id()+" "+need.pin()+".";
        }
        return "";
    }

    private static boolean matches(Need need,Installed mod){
        return Installer.client(mod.mod().meta())&&need.id().equals(mod.project())&&
            (need.pin().isEmpty()||need.pin().equals(mod.source().str("id")));
    }

    private void recheck()throws IOException{
        validateTarget();
        if(!snapshot.equals(snapshot(null))||!ownership.equals(UpdateOwnership.read(target)))
            throw skip("Cluster files or OneClient ownership changed. Check for updates again.");
    }

    Path apply()throws IOException{
        validateTarget();
        for(Change change:changes){
            requireAllowedProject(change.source().str("project_id"));
            requireAllowedRequirements(dependencies(change.source()).required());
            Path live=mods.resolve(change.file().name());
            var current=ModEntry.read(live,target.oneClientData(),loader,game,true);
            if(current.state().location().protectedEntry() ||
                !current.state().equals(snapshot.get(change.file().name()).active()))
                throw skip("Mod changed or became linked: "+live.getFileName());
            Installer.requireAllowedMod(current.mod());
            Installer.requireAllowedMod(Installer.inspect(change.file().staged(),loader,game));
        }
        return UpdateFiles.apply(mods,changes.stream().map(Change::file).toList(),this::recheck,report,UpdateFiles::atomicSwap);
    }

    @Override public void close()throws IOException{
        try(var entries=Files.list(stage)){
            for(Path p:entries.toList())Files.delete(p);
        }
        Files.delete(stage);
    }
}
