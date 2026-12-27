import java.io.*;
import java.nio.file.*;
import java.util.*;

// Only stored FPS display preferences. No runtime activation claim.
// The comparison report and user-provided version strings never grant write access.
final class FpsTransfer {
    static final String DOC="config/sodium-extra-options.json";
    private static final String EXTRA="sodium-extra", CORE="sodium";
    private static final List<String> KEYS=List.of("/extra_settings/show_fps",
        "/extra_settings/show_f_p_s_extended");
    private record Build(String extra,String extraHash,String core,String coreHash){}
    private static final Map<String,Build> BUILDS=Map.of(
        "26.4.1",new Build("0.9.10+mc26.4.1",
            "dadfdc81397fdf105a86660021f61a0c61fa92b3ffca4353926326a963be73ca28c4315348ccfab95653235596d16b29f42912a74035bf4c109dab4f686c93cc",
            "0.9.4+mc26.4",
            "e4dea8840af5397584f0b665b6acc551ce0170e41f47428b11f18755269203c7ab3133d89e171ea28af14dfdad279e328252246e7d1d137315e258df6cb3f391"),
        "1.21.11",new Build("0.9.6+mc1.21.11",
            "71ab2ff88c5dfcd1908cdda802f4e84c9e5c82187a14c3fc3f8a9841eea80053a68e4e10d142144780198c3c0cfce8872bd64de295ad3d5dde08e068661b6ae3",
            "0.8.15+mc1.21.11",
            "3b1b7f8616e65abeff433f7f104b58aa23ae8dc600452bbf44fc31fa384732a5d006df332dfb9784cf2a2eac220fc48ebc7547c023ad564f404a034b4b20fdb5"),
        "1.20.1",new Build("0.5.9+mc1.20.1",
            "c47b765f8e062ca7e3471fe5e74aabdf56160d5b67b64dfcca8c177ede914715097ae4e94defe2a6b02bf86ccba1e7bf471073c71bb126e51adf21e54c5864e3",
            "0.5.12-beta.2+mc1.20.1",
            "e6906b77e709c17bfe445d065353010853cad58a65252f70f9e7e06113156f21c85e91a71e5ccebb4ea0f0168280737bb12ae407e115a9f1df3b5e8d21b87ec5"));

    static final class Evidence {
        private UpdateOwnership previewOwnership;
        private final Map<String,List<Json>> claims=new HashMap<>();
        private final Map<String,String> hashes=new HashMap<>(),names=new HashMap<>(),sha1=new HashMap<>();
        void record(String name,Installer.Mod mod,byte[] bytes)throws IOException{
            for(Json m:mod.closure())for(String id:Installer.identities(m))
                claims.computeIfAbsent(id,k->new ArrayList<>()).add(m);
            String id=mod.meta().str("id");
            if(!Installer.client(mod.meta())||!Set.of(EXTRA,CORE).contains(id))return;
            names.put(id,name);
            hashes.put(id,ManagedJars.hash(bytes,"SHA-512"));
            sha1.put(id,ManagedJars.hash(bytes,"SHA-1"));
        }
        private String dependencyIssue(Target t,Json owner){
            var runtime=Map.of("minecraft",t.game(),"fabricloader",t.build(),"java",t.javaVersion());
            var dependencies=owner.get("depends");
            for(String id:dependencies.keys()){
                String version=runtime.get(id);
                if(version==null){
                    var options=claims.getOrDefault(id,List.of());
                    if(options.size()!=1||!id.equals(options.getFirst().str("id")))return "missing or ambiguous dependency "+id;
                    version=options.getFirst().str("version");
                }
                if(!Installer.accepts(dependencies.get(id),version))return "unsupported dependency "+id;
            }
            for(String field:List.of("breaks","conflicts"))for(String id:owner.get(field).keys())
                for(Json m:claims.getOrDefault(id,List.of()))try{
                    if(Versions.accepts(owner.get(field).get(id),m.str("version")))return "declared conflict with "+id;
                }catch(RuntimeException unknown){return "unresolved conflict with "+id;}
            return "";
        }
        String issue(SettingsInventory state,Build b)throws IOException{
            var ownership=UpdateOwnership.preview(state.target);
            if(previewOwnership==null)previewOwnership=ownership;
            else if(!previewOwnership.equals(ownership))throw new IOException("OneClient ownership changed. Preview again.");
            if(!ownership.linkedPackHash().isBlank()||!ownership.packWants().isEmpty())
                return "modpack ownership unresolved";
            for(String id:List.of(EXTRA,CORE)){
                var providers=claims.getOrDefault(id,List.of());
                String version=id.equals(EXTRA)?b.extra:b.core;
                String hash=id.equals(EXTRA)?b.extraHash:b.coreHash;
                if(providers.size()!=1||!version.equals(state.mods.get(id))||!hash.equals(hashes.get(id)))
                    return "requires one exact "+id+" "+version+" build without competing providers";
                String file=names.get(id);
                ownership.checkObserved(file,sha1.get(id));
                var link=ownership.links().get(file);
                String project=id.equals(EXTRA)?"PtjYWJkn":"AANobbMI";
                if(link!=null&&(!link.enabled()||link.ambiguous()||
                    link.projects().stream().anyMatch(p->!p.equals(project))))return "ambiguous launcher record for "+id;
                String issue=dependencyIssue(state.target,providers.getFirst());
                if(!issue.isEmpty())return issue;
            }
            return "";
        }
    }

    private static String issue(SettingsInventory s)throws IOException{
        if(s.target.hotbarRoot()==null||!s.target.root().equals(s.game))return "shared directory or uncertain owner";
        Build b=BUILDS.get(s.target.game());
        if(b==null)return "unsupported game";
        if(s.owned.contains(DOC)||s.owned.contains("options.txt"))return "OneClient override";
        if(!s.files.containsKey(DOC)||!s.files.containsKey("options.txt"))return "missing baseline document";
        try{
            var options=PreferenceDocument.options(s.files.get("options.txt"));
            if(options.duplicates.contains("version")||
               !SettingsRules.VERSIONS.get(s.target.game()).equals(options.values.get("version")))
                return "options DataVersion mismatch or ambiguity";
            var doc=PreferenceDocument.json(s.files.get(DOC));
            if(!doc.objects.contains("/extra_settings"))return "missing extra_settings object";
            for(String key:KEYS)if(!Set.of("false","true").contains(doc.values.getOrDefault(key,"")))
                return "missing or non-boolean "+key;
            if(doc.values.get(KEYS.get(0)).equals("false")&&doc.values.get(KEYS.get(1)).equals("true"))
                return "extended display set while the FPS counter is off";
        }catch(RuntimeException malformed){return "ambiguous or malformed document";}
        try(var root=new PinnedDirectory(s.game)){SettingsWrite.previous(root);}
        return s.evidence.issue(s,b);
    }

    private final List<SettingsInventory> states;
    private final List<SettingsWrite.Edit> edits=new ArrayList<>();
    private final String summary;
    private boolean used;
    private FpsTransfer(List<SettingsInventory> all,String comparison)throws IOException{
        states=List.copyOf(all);
        var source=states.getFirst();
        SettingsCopy.validateSelection(source.target,states.stream().skip(1).map(s->s.target).toList());
        var out=new StringBuilder("UNTESTED CANDIDATE • Sodium Extra FPS display only\n")
            .append("Only APPLY rows below can change. All other settings, including coordinates, are omitted.\n")
            .append("Stored preferences only. Actual rendering and mod activation are unverified.\n")
            .append("Source  ").append(source.identity()).append('\n');
        String sourceProblem=issue(source);
        for(var dest:states.subList(1,states.size())){
            out.append("\nTarget  ").append(dest.identity()).append('\n');
            String reason=sourceProblem.isEmpty()?issue(dest):"source — "+sourceProblem;
            if(!reason.isEmpty()){out.append("SKIP  ").append(reason).append('\n');continue;}
            var from=PreferenceDocument.json(source.files.get(DOC));
            var to=PreferenceDocument.json(dest.files.get(DOC));
            var changes=new LinkedHashMap<String,String>();
            for(String key:KEYS){
                String before=to.values.get(key),next=from.values.get(key);
                if(before.equals(next)){out.append("KEEP  ").append(key).append(" already matches\n");continue;}
                out.append("APPLY  ").append(key).append("  ").append(before).append(" → ").append(next).append('\n');
                changes.put(key,next);
            }
            if(changes.isEmpty())continue;
            String replacement=to.edit(changes);
            var expected=new LinkedHashMap<>(to.values);
            expected.putAll(changes);
            if(!PreferenceDocument.json(replacement).values.equals(expected))throw SettingsInventory.drift();
            Path path=dest.game.resolve(DOC);
            edits.add(new SettingsWrite.Edit(dest.game,dest.directories.get(dest.game),DOC,
                dest.directories.get(path.getParent()),dest.watched.get(path),to.text,replacement));
        }
        summary=out.append("\nFiles to update  ").append(edits.size()).append("\nDocument  ").append(DOC)
            .append("\n\nOther differences follow for reference only.\n").append(comparison).toString();
    }
    static FpsTransfer preview(List<SettingsInventory> all,String comparison)throws IOException{
        return new FpsTransfer(all,comparison);
    }
    String summary(){return summary;}
    int count(){return edits.size();}
    synchronized SettingsWrite.Result apply()throws IOException{
        if(used||edits.isEmpty())throw new IOException("No unused changes. Preview again.");
        used=true;
        for(var state:states)state.verify();
        return SettingsWrite.apply(List.copyOf(edits),(installed,archives)->{
            for(var state:states){
                state.verifyDuringWrite(installed,archives);
                if(state==states.getFirst()||edits.stream().anyMatch(e->e.root().equals(state.game))){
                    String why=state.evidence.issue(state,BUILDS.get(state.target.game()));
                    if(!why.isEmpty())throw new IOException("Ownership or dependency changed — "+why);
                }
            }
            SettingsInventory.requireGameClosed();
        },(phase,index)->{
            // Do not widen the final interval between the file identity check and swap.
            if(phase.equals("intent"))SettingsInventory.requireGameClosed();
        });
    }
}
