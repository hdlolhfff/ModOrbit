import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

class ModUpdates extends Resolver implements AutoCloseable {
    private static final Set<String> EXCLUDED_MOD_IDS=Set.of(
        "baritone","baritone-meteor","baritone_controller","baritone-controller",
        "meteor-client","meteor_client","meteor-rejects","meteor-plus","meteorplus");
    private record Installed(String name,String hash,Installer.Mod mod,Json source) {
        String project(){return source.str("project_id");}
    }
    record Candidate(String name,String original,String replacement){}
    record Change(Candidate file,String from,String to,String upstream,Installer.Mod mod,Json source){}
    final Target target;
    final Path mods;
    final String javaVersion;
    final Consumer<String> report;
    final List<Change> changes=new ArrayList<>();
    private Map<String,String> snapshot;
    private UpdateOwnership ownership;
    private Map<String,Installer.Observed> managedProof;
    private long plannedAt;
    private final Map<String,Set<String>> managedLinks=new HashMap<>();
    private final Set<String> unmatched=new HashSet<>();
    private final Map<String,String> metadataProblems=new HashMap<>();
    private final Map<String,Deque<Json>> remaining=new LinkedHashMap<>();
    private final Map<String,Integer> transfers=new HashMap<>();

    ModUpdates(Target target,String javaVersion,Consumer<String> report)throws IOException{
        super(target.game(),target.loader());
        this.target=target;
        this.mods=target.mods();
        this.javaVersion=javaVersion;
        this.report=report;
    }

    void preview()throws IOException{
        validateTarget();
        verifyGame();
        prepare(UpdateOwnership.preview(target));
        try{recheck();}
        catch(IOException|RuntimeException failure){changes.clear();throw failure;}
    }

    private void validateTarget()throws IOException{
        target.revalidate();
        if(target.oneClientData()==null||!target.installIssue().isBlank())
            throw skip(target.oneClientData()==null?"Select an initialized OneClient Fabric cluster.":target.installIssue());
        if(!javaVersion.matches("[0-9]+([.][0-9]+)*([+-].*)?"))throw skip("Specify the target's game Java version.");
        Target.validateMods(mods);
    }

    void prepare(UpdateOwnership owner)throws IOException{
        if(ownership!=null)throw skip("Create a new update preview");
        ownership=owner;
        snapshot=snapshot();
        boolean links=snapshot.entrySet().stream().anyMatch(e->e.getValue().isEmpty()&&
            e.getKey().toLowerCase(Locale.ROOT).endsWith(".jar"));
        try(Installer scan=links?new Installer(target,game,loader,report):null){
            inspectAndPlan(scan);
            if(scan!=null){
                scan.verifyScan();
                managedProof=scan.scanProof();
            }
            if(!snapshot.equals(snapshot()))throw skip("Cluster changed during preview");
        }catch(IOException|RuntimeException failure){
            changes.clear();
            throw failure;
        }
    }

    private void ownerCheck(String name,String hash)throws IOException{
        ownership.checkObserved(name,hash);
    }
    private void inspectAndPlan(Installer scan)throws IOException{
        List<Installed> installed=new ArrayList<>();
        List<String> hashes=new ArrayList<>();
        boolean incomplete=false;
        for(var entry:snapshot.entrySet()){
            String name=entry.getKey();
            String hash=entry.getValue();
            if(name.toLowerCase(Locale.ROOT).endsWith(".disabled")){
                report.accept("DISABLED  "+name);
                continue;
            }
            try{
                Installer.Mod mod;
                if(scan!=null){
                    ownerCheck(name,scan.observedSha1(name));
                    mod=scan.existing.get(name);
                    if(mod==null)throw skip("Missing verified JAR");
                    if(hash.isEmpty()){
                        if(!Files.isSymbolicLink(mods.resolve(name)))throw skip("Unverified link");
                        hash=scan.scannedHash(name);
                        managedLinks.put(name,scan.scannedProjects(name));
                        report.accept("PRESERVE  "+name+"  Verified managed link");
                    }else if(!hash.equals(scan.scannedHash(name)))throw skip("Cluster changed during scan");
                }else try(var dir=new PinnedDirectory(mods)){
                    byte[] bytes=dir.read(name,dir.find(name),LIMIT);
                    if(!hash.equals(ManagedJars.hash(bytes,"SHA-512")))throw skip("Cluster changed during inspection");
                    ownerCheck(name,ManagedJars.hash(bytes,"SHA-1"));
                    mod=Installer.inspect(bytes);
                }
                if(risk(mod))groupRisk=true;
                installed.add(new Installed(name,hash,mod,new Json(null)));
                // Hash metadata is needed for conflicts and reverse pins even for
                // preserved mods. No project release or payload is requested here.
                if(Installer.client(mod.meta()))hashes.add(hash);
            }catch(IOException | RuntimeException ex){
                incomplete=true;
                report.accept("UNKNOWN  "+name+"  "+ex.getMessage());
            }
        }
        if(favoritaTarget())report.accept(favoritaReport(installed.stream().map(Installed::mod).toList()));
        if(incomplete){
            report.accept("Updates are blocked because at least one active JAR could not be inspected for conflicts.");
            return;
        }
        Map<String,Json> sources=hashes.isEmpty()?Map.of():lookup(hashes.stream().distinct().toList());
        sources.values().forEach(this::checkInstalledEvidence);
        requireCompleteDiscovery();
        if(!installed.isEmpty())indexLocal(target);
        for(int round=0;round<32;round++){
            plannedAt=evidenceGeneration();
            remaining.clear();
            metadataProblems.clear();
            unmatched.clear();
            if(planFromEvidence(installed,sources))return;
            sources=localSources(new TreeSet<>(hashes));
            requireCompleteDiscovery();
        }
        throw skip("Update evidence did not stabilize");
    }

    private boolean planFromEvidence(List<Installed> installed,Map<String,Json> sources)throws IOException{
        List<Installed> identified=installed.stream().map(old->
            new Installed(old.name(),old.hash(),old.mod(),source(sources,old.hash()))).toList();
        for(Installed old:identified)if(old.source().value()!=null&&!uncertainReverseRecord(old.source()))
            verifyEmbedded(dependencies(old.source()).artifacts(),old.mod().nested());
        restricted(identified); // Quarantine malformed records before requesting release lists.
        // Discover digest evidence from every selectable project before
        // transferring the first payload, independent of directory order.
        for(Installed old:identified){
            try{
                if(metadataProblems.containsKey(old.name()))continue;
                List<Json> releases=eligible(old,identified);
                if(!releases.isEmpty())remaining.put(old.name(),new ArrayDeque<>(releases));
            }catch(IOException | RuntimeException ex){
                report.accept("SKIP  "+old.name()+"  "+ex.getMessage());
            }
        }
        if(plannedAt!=evidenceGeneration())return false;
        Set<String> unsafe=restricted(identified);
        advance(identified,identified,unsafe);
        validatePlan(identified,unsafe);
        if(plannedAt!=evidenceGeneration())throw skip("Installed evidence changed during update checks");
        requireCompleteDiscovery();
        for(Change change:changes)report.accept("UPDATE  "+change.file().name()+"  "+change.from()+" → "+change.to()+
            "  (preview only, "+change.upstream()+")");
        report.accept("\nUPDATE PREVIEW  "+changes.size()+" replacement(s) in "+mods);
        return true;
    }

    private Map<String,String> snapshot()throws IOException{
        Map<String,String> state=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Target.validateMods(mods);
        if(Files.notExists(mods,NOFOLLOW_LINKS))return state;
        try(var stream=Files.list(mods)){
            var paths=stream.filter(path->{
                String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
                return name.endsWith(".jar")||name.endsWith(".jar.disabled");
            }).sorted().toList();
            for(int start=0;start<paths.size();start+=PreviewWork.PAGE_WINDOW){
                var group=paths.subList(start,Math.min(paths.size(),start+PreviewWork.PAGE_WINDOW));
                var results=workers.batch(group,path->Files.isRegularFile(path,NOFOLLOW_LINKS)
                    ?UpdateFiles.hash(path,"SHA-512"):"");
                for(int i=0;i<group.size();i++){
                    String name=group.get(i).getFileName().toString();
                    var result=results.get(i);
                    if(result.failure()!=null)throw new IOException("Cannot check "+name,result.failure());
                    if(state.putIfAbsent(name,result.value())!=null)throw skip("Ambiguous JAR filenames: "+name);
                }
            }
        }
        return state;
    }


    private String ownedBlock(String name){
        var record=ownership.links().get(name);
        return record!=null&&record.enabled()?Installer.blockedProject(record.projects()):"";
    }
    private Set<String> knownProjects(Installed item){
        Set<String> ids=new HashSet<>(item.mod().contentProjects());
        ids.addAll(possibleOwners(item.hash()));
        ids.addAll(managedLinks.getOrDefault(item.name(),Set.of()));
        if(!item.project().isBlank())ids.add(item.project());
        var link=ownership.links().get(item.name());
        if(link!=null&&link.enabled())ids.addAll(link.projects());
        return ids;
    }
    private boolean conflicts(Need need,Installed item){
        if(!Installer.client(item.mod().meta())||!knownProjects(item).contains(need.id()))return false;
        // A preserved project identified only by ownership or Fabric has no
        // verified Modrinth version. A pinned conflict cannot be ruled out.
        return need.pin().isEmpty()||!item.project().equals(need.id())||
            item.source().str("id").isEmpty()||need.pin().equals(item.source().str("id"));
    }
    private Set<String> restricted(List<Installed> effective){
        Map<String,Installer.Provider> graph=new HashMap<>();
        for(var item:effective){
            var projects=knownProjects(item);
            List<Need> edges=List.of();
            var hints=ownership.links().get(item.name());
            boolean uncertain=risk(item.mod())||held(item.source())||item.source().value()==null||hints!=null&&hints.enabled()&&
                (hints.ambiguous()||hints.projects().stream().anyMatch(id->!id.equals(item.project())))||
                managedLinks.getOrDefault(item.name(),Set.of()).stream().anyMatch(id->!id.equals(item.project()));
            if(uncertain&&unmatched.add(item.name()))report.accept("PRESERVE  "+item.name()+
                "  Public source unavailable. Cannot verify upstream pins. Related changes will be skipped.");
            if(!uncertain)try{
                Dependencies deps=dependencies(item.source());
                if(needsFavorita(deps))uncertain=true;
                for(Need child:deps.embedded())if(!blockedName(child.id()).isEmpty())projects.add(child.id());
                edges=deps.edges();
            }catch(IOException ex){
                uncertain=true;
                if(metadataProblems.putIfAbsent(item.name(),ex.getMessage())==null)
                    report.accept("SKIP  "+item.name()+"  "+ex.getMessage());
            }
            String blocked=Installer.blockedProject(projects);
            if(!blocked.isEmpty())prohibit(item.hash(),blocked);
            graph.put(item.name(),new Installer.Provider(item.mod(),projects,edges,uncertain||blockedHashes.containsKey(item.hash())));
        }
        return Installer.restricted(graph);
    }

    private List<Json> eligible(Installed old,List<Installed> installed)throws IOException{
        if(LANGUAGE_RELOAD.equals(old.project()))throw skip("Language Reload is recognized for compatibility checks only.");
        checkProject(old.project());
        if(isSlug(old.project())&&!canonical(old.project()).equals(old.project()))
            throw skip("Expected a canonical upstream project identifier");
        String blocked=ownedBlock(old.name());
        if(blocked.isEmpty())blocked=Installer.blockedIdentity(old.mod());
        if(!blocked.isEmpty())throw skip("Download blocked for "+blocked+" (existing JAR preserved)");
        if(managedLinks.containsKey(old.name()))throw skip("Verified managed link preserved");
        if(!Installer.client(old.mod().meta()))throw skip("Server-only mod.");
        String restriction=ownership.restriction(old.name(),mods.resolve(old.name()),old.project());
        if(!restriction.isEmpty())throw skip(restriction);
        var link=ownership.links().get(old.name());
        if(link!=null&&link.enabled()&&link.projects().stream().anyMatch(id->!id.equals(old.project())))
            throw skip("Conflicting ownership evidence");
        if(!Collections.disjoint(old.mod().ids(),EXCLUDED_MOD_IDS))
            throw skip("Excluded project.");
        if(old.project().isBlank())throw skip("Unknown source. No unique public match. Upstream reverse constraints unavailable.");
        if(installed.stream().filter(other->other.project().equals(old.project())).count()!=1||
            installed.stream().anyMatch(other->other!=old&&Installer.overlap(old.mod(),other.mod())))
            throw skip("Ambiguous project or an installed duplicate mod ID.");
        if(!compatible(old.source()))throw skip("The installed release does not declare this Minecraft version and loader.");
        Versions.parse(old.mod().meta().str("version"));
        Instant published=date(old.source());
        if(published.equals(Instant.MIN))throw skip("Installed release has no valid publication time.");
        var matching=projectReleases(old.project(),true).stream().filter(v->old.project().equals(v.str("project_id"))).toList();
        indexContent(matching);
        if(matching.stream().map(v->v.str("id")).distinct().count()!=matching.size())
            throw skip("Duplicate project release identity");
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
            return List.of();
        }
        if(eligible.size()>1&&date(eligible.get(0)).equals(date(eligible.get(1))))
            throw skip("Multiple newer releases share the latest publication time.");
        return eligible;
    }
    private record Request(Installed old,Json version,Json jar,String hash){}
    private record Inspection(Installer.Mod mod,Exception invalid){}
    private Inspection inspectUpdate(Request request)throws IOException{
        String url=request.jar().str("url");
        byte[] data=downloads.archive(url,request.hash(),request.jar().str("filename"),fileSize(request.jar()),()->download(url));
        try{return new Inspection(Installer.inspect(data),null);}
        catch(IOException|RuntimeException ex){return new Inspection(null,ex);}
    }
    private void advance(List<Installed> requested,List<Installed> installed,Set<String> unsafe)throws IOException{
        var pending=new ArrayDeque<>(requested);
        while(!pending.isEmpty()){
            var batch=new ArrayList<Request>();
            var hashes=new HashSet<String>();
            while(!pending.isEmpty()&&batch.size()<archiveBatch()){
                Installed old=pending.removeFirst();
                var queue=remaining.get(old.name());
                if(queue==null||queue.isEmpty())continue;
                try{
                    var next=propose(old,installed,unsafe,queue);
                    if(!hashes.add(next.hash())){
                        queue.addFirst(next.version());
                        pending.addFirst(old);
                        break;
                    }
                    batch.add(next);
                }catch(IOException|RuntimeException ex){
                    queue.clear();
                    report.accept("SKIP  "+old.name()+"  "+ex.getMessage());
                }
            }
            requireCompleteDiscovery();
            if(plannedAt!=evidenceGeneration())throw skip("Installed evidence changed during update checks");
            for(Request item:batch){
                checkDigest(item.hash());
                transfers.merge(item.old().name(),1,Integer::sum);
                report.accept("Checking  "+item.jar().str("filename"));
            }
            var results=workers.batch(batch,this::inspectUpdate);
            for(int i=0;i<batch.size();i++){
                var item=batch.get(i);
                var result=results.get(i);
                String name=item.old().name();
                if(result.failure()!=null){
                    remaining.get(name).clear();
                    report.accept("SKIP  "+name+"  "+result.failure().getMessage());
                    continue;
                }
                try{
                    if(result.value().invalid()!=null)throw result.value().invalid();
                    checkDigest(item.hash());
                    changes.add(validateUpdate(item,result.value().mod()));
                }catch(Exception ex){
                    report.accept("SKIP release "+name+" "+item.version().str("id")+"  "+ex.getMessage());
                    if(!remaining.get(name).isEmpty())pending.addLast(item.old());
                }
            }
        }
    }
    private Request propose(Installed old,List<Installed> installed,Set<String> unsafe,Deque<Json> queue)throws IOException{
        String reason="No verified newer release.";
        while(!queue.isEmpty()&&transfers.getOrDefault(old.name(),0)<5){
            Json version=queue.removeFirst();
            if(!queue.isEmpty()&&date(version).equals(date(queue.getFirst())))
                throw skip("Ambiguous fallback publication time");
            Json jar;
            try{jar=primaryJar(version);}
            catch(IOException invalid){reason="Release has no unambiguous primary mod JAR.";continue;}
            String hash=jar.get("hashes").str("sha512");
            if(!hash.matches("[0-9a-f]{128}")||snapshot.containsValue(hash)||installed.stream().anyMatch(i->hash.equals(i.hash()))){
                reason="Replacement has an invalid digest or its bytes are already present in the cluster.";
                continue;
            }
            try{
                if(!releaseIdentity(version)||held(version))throw new PolicyBlocked("Invalid or held release "+version.str("id"));
                Dependencies deps=dependencies(version);
                guardGroup(old.project(),deps.edges());
                checkDependencies(deps);
                checkDigest(hash);
                for(Need need:deps.edges())for(Installed other:installed)
                    if(unsafe.contains(other.name())&&knownProjects(other).contains(need.id()))
                        throw new PolicyBlocked("Required dependency blocked through "+other.name());
                for(Need conflict:deps.incompatible())for(Installed other:installed)
                    if(!blockedName(conflict.id()).isEmpty()&&conflicts(conflict,other))
                        throw new PolicyBlocked("Incompatible with preserved "+other.name());
            }catch(PolicyBlocked ex){
                reason=ex.getMessage();
                report.accept("SKIP release "+old.name()+" "+version.str("id")+"  "+reason);
                continue;
            }
            checkArtifact(old.project(),version.str("id"),jar.str("url"));
            requireCompleteDiscovery();
            return new Request(old,version,jar,hash);
        }
        throw skip(reason);
    }
    private Change validateUpdate(Request request,Installer.Mod candidate)throws IOException{
        Installed old=request.old();
        Json version=request.version(),jar=request.jar();
        String hash=request.hash(),oldVersion=old.mod().meta().str("version");
        Versions current=Versions.parse(oldVersion);
        guardMod(candidate);
        if(!Installer.blockedIdentity(candidate).isEmpty())prohibit(hash,Installer.blockedIdentity(candidate));
        Installer.checkCandidate(candidate);
        bindPayload(hash,dependencies(version).artifacts(),candidate.nested());
        String next=candidate.meta().str("version");
        if(!Installer.client(candidate.meta())||!old.mod().meta().str("id").equals(candidate.meta().str("id")))
            throw skip("Replacement changes the original Fabric mod ID or client environment.");
        if(Versions.parse(next).compareTo(current)<=0)
            throw skip("Replacement manifest does not declare a strictly newer version.");
        var runtime=runtimeProviders();
        if(Installer.incompatible(candidate,runtime)||!missingFabric(candidate,runtime,true).isBlank())
            throw skip("Replacement rejects the selected Minecraft, Fabric Loader or Java version.");
        return new Change(new Candidate(old.name(),old.hash(),hash),
            oldVersion,next,jar.str("filename"),candidate,version);
    }

    boolean compatible(Json v){return v.get("game_versions").has(game)&&v.get("loaders").has(loader);}

    private static Instant date(Json version){
        try{return Instant.parse(version.str("date_published"));}
        catch(RuntimeException ex){return Instant.MIN;}
    }

    byte[] download(String url)throws IOException{return fetch(url,LIMIT);}

    private Map<String,Set<String>> runtimeProviders(){
        return new HashMap<>(Map.of("minecraft",Set.of(game),"fabricloader",Set.of(target.build()),"java",Set.of(javaVersion)));
    }

    private void validatePlan(List<Installed> installed,Set<String> unsafe)throws IOException{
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
            Set<String> excluded=restricted(effective);
            for(Change change:List.copyOf(changes)){
                String problem;
                try{
                    checkDigest(change.file().replacement());
                    verifyEmbedded(dependencies(change.source()).artifacts(),change.mod().nested());
                    problem=excluded.contains(change.file().name())?"Required dependency blocked through an unsafe provider":
                    validateChange(change,installed,effective,originalProviders,providers);
                }catch(IOException blocked){problem=blocked.getMessage();}
                if(!problem.isBlank()){
                    report.accept("SKIP  "+change.file().name()+"  "+problem);
                    changes.remove(change);
                    for(Installed old:installed)if(old.name().equals(change.file().name()))advance(List.of(old),installed,unsafe);
                    removed=true;
                    break; // Rebuild the graph before judging another change.
                }
            }
        }while(removed&&!changes.isEmpty());
    }

    private String validateChange(Change change,List<Installed> original,List<Installed> effective,
                                  Map<String,Set<String>> before,Map<String,Set<String>> after){
        String problem=missingFabric(change.mod(),after,false);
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
                for(Json meta:other.mod().closure())for(String id:meta.get("depends").keys()){
                    if(!affected.contains(id)||Objects.equals(before.get(id),after.get(id)))continue;
                    if(!satisfies(meta.get("depends").get(id),after.getOrDefault(id,Set.of())))
                        return other.name()+" requires "+id+" "+meta.get("depends").get(id)+".";
                }
                // An unknown origin cannot clear an upstream pin just because
                // the local Fabric predicate accepts the proposed version.
                if(other.project().isBlank()||metadataProblems.containsKey(other.name())){
                    for(Json meta:other.mod().closure())for(String field:List.of("depends","breaks","conflicts"))
                        if(!Collections.disjoint(affected,meta.get(field).keys()))
                            return other.name()+" has unverified reverse constraints for "+previous.project()+".";
                }
                if(uncertainReverse(other.source(),previous.project())||unresolvedTarget(other.hash(),previous.project()))
                    return other.name()+" has unverified upstream constraints for "+previous.project()+".";
                if(!metadataProblems.containsKey(other.name())&&!other.project().isBlank()){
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

    private static String missingFabric(Installer.Mod mod,Map<String,Set<String>> providers,boolean runtimeOnly){
        for(Json meta:mod.closure())for(String id:meta.get("depends").keys()){
            if(runtimeOnly&&!providers.containsKey(id))continue;
            Json rule=meta.get("depends").get(id);
            if(!satisfies(rule,providers.getOrDefault(id,Set.of())))
                return meta.str("id")+" requires "+id+" "+rule+".";
        }
        return "";
    }

    private String missingUpstream(Json version,List<Installed> effective,String project)throws IOException{
        Dependencies deps=dependencies(version);
        for(Need need:deps.edges()){
            if(!project.isEmpty()&&!project.equals(need.id()))continue;
            var matches=effective.stream().filter(mod->mod.project().equals(need.id())).toList();
            if(matches.size()!=1||!matches(need,matches.getFirst()))
                return "Requires installed Modrinth project "+need.id()+" "+need.pin()+".";
        }
        for(Need need:deps.incompatible()){
            if(!project.isEmpty()&&!project.equals(need.id()))continue;
            if(effective.stream().anyMatch(mod->conflicts(need,mod)))
                return "Incompatible with installed Modrinth project "+need.id()+" "+need.pin()+".";
        }
        return "";
    }

    private static boolean matches(Need need,Installed mod){
        return Installer.client(mod.mod().meta())&&need.id().equals(mod.project())&&
            (need.pin().isEmpty()||need.pin().equals(mod.source().str("id")));
    }

    void verifyManagedProof()throws IOException{
        if(managedProof==null)return;
        try(Installer scan=new Installer(target,game,loader,report)){
            if(!managedProof.equals(scan.scanProof()))throw skip("Managed cluster changed after preview");
            scan.verifyScan();
        }catch(IOException|RuntimeException failure){
            changes.clear();
            throw failure;
        }
    }
    private void recheck()throws IOException{
        validateTarget();
        if(!snapshot.equals(snapshot())||!ownership.equals(UpdateOwnership.preview(target)))
            throw skip("Cluster files or OneClient ownership changed. Check for updates again.");
        verifyManagedProof();
    }

    // Atomic replacement has no compare-by-identity precondition. Keep this workflow read-only.
    Path apply()throws IOException{
        throw skip("Replacement disabled: cannot guarantee the original file identity at swap");
    }

    @Override public void close()throws IOException{workers.close();changes.clear();}
}
