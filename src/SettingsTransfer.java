import java.io.*;
import java.nio.file.*;
import java.util.*;

// Independent opt-in scalar transfer. A comparison Report is never an authorization.
// No production field has semantic approval. No config file or UI can supply a policy.
final class SettingsTransfer {
    static final List<Mapping> APPROVED=List.of();
    record Mapping(String fromVersion,String toVersion,String document,String field,Set<String> domain){
        Mapping{
            domain=Set.copyOf(domain);
            if(!SettingsRules.files().contains(document)||field.equals("version")||domain.isEmpty()||
               domain.stream().anyMatch(s->s.isEmpty()||s.contains("\n")||s.contains("\r")))
                throw new IllegalArgumentException("Invalid scalar policy");
        }
    }
    record Side(Path root,boolean shared,Set<String> protectedFiles){
        Side{protectedFiles=Set.copyOf(protectedFiles);}
    }
    private record Baseline(Path path,PinnedDirectory.Id parent,PinnedDirectory.Stamp stamp,String text){
        static Baseline read(Path path)throws IOException{
            if(!path.endsWith("options.txt")&&path.getParent().endsWith("config")){
                try(var root=new PinnedDirectory(path.getParent().getParent())){
                    var entry=root.find("config");
                    if(entry==null)return new Baseline(path,root.id,null,null);
                    if(entry.type()!=0040000||!root.names().contains("config"))
                        throw new IOException("Redirected or ambiguous config directory");
                }
            }
            try(var d=new PinnedDirectory(path.getParent())){
                String name=path.getFileName().toString();
                var stamp=d.find(name);
                return new Baseline(path,d.id,stamp,stamp==null?null:SettingsWrite.contents(d,name,stamp));
            }
        }
        void check(PinnedDirectory.Stamp installed)throws IOException{
            var now=read(path);
            if(!now.parent.equals(parent)||(installed==null?!equals(now):!installed.equals(now.stamp)))
                throw new IOException("Snapshot drift at "+path);
        }
        public String toString(){return path.toString();}
    }
    private final Map<Path,Baseline> snapshots=new LinkedHashMap<>();
    private final List<SettingsWrite.Edit> edits=new ArrayList<>();
    private final List<String> lines=new ArrayList<>();
    private final SettingsCopy.Guard guard;
    private boolean consumed;
    private Baseline capture(Path path)throws IOException{
        var old=snapshots.get(path);
        if(old!=null)return old;
        var observed=Baseline.read(path);
        snapshots.put(path,observed);
        return observed;
    }
    private static PreferenceDocument parse(String name,String text)throws IOException{
        try{return name.equals("options.txt")?PreferenceDocument.options(text):PreferenceDocument.json(text);}
        catch(IllegalArgumentException e){throw new IOException("Ambiguous document "+name,e);}
    }
    private static String version(Baseline file)throws IOException{
        if(file.text==null)throw new IOException("Missing options baseline");
        String value=parse("options.txt",file.text).values.get("version");
        if(value==null||value.isBlank())throw new IOException("Missing document version");
        return value;
    }
    private SettingsTransfer(Side source,List<Side> destinations,List<Mapping> rules,SettingsCopy.Guard guard)throws IOException{
        this.guard=guard;
        if(rules.isEmpty()){
            lines.add("OMITTED all fields. No approved transfer mappings. Comparison only.");
            return;
        }
        guard.check();
        if(source.shared||destinations.isEmpty())throw new IOException("Dedicated source and destinations required");
        var origin=capture(source.root.resolve("options.txt"));
        String from=version(origin);
        var ids=new HashSet<PinnedDirectory.Id>();
        ids.add(origin.parent);
        for(var dest:destinations){
            if(dest.shared)throw new IOException("Shared destination refused");
            var target=capture(dest.root.resolve("options.txt"));
            if(!ids.add(target.parent))throw new IOException("Repeated physical game root");
            String to=version(target);
            lines.add("DESTINATION "+SettingsIdentity.display(dest.root.toString()));
            var proposals=new LinkedHashMap<String,Map<String,String>>();
            for(var rule:rules){
                String name=rule.document;
                String label=name+" "+rule.field;
                if(!from.equals(rule.fromVersion)||!to.equals(rule.toVersion)){
                    lines.add("OMITTED "+label+" (version pair)");continue;
                }
                if(source.protectedFiles.contains(name)||dest.protectedFiles.contains(name)){
                    lines.add("OMITTED "+label+" (managed)");continue;
                }
                var a=capture(source.root.resolve(name));
                var b=capture(dest.root.resolve(name));
                if(a.text==null||b.text==null){lines.add("OMITTED "+label+" (missing document)");continue;}
                String x=parse(name,a.text).values.get(rule.field),y=parse(name,b.text).values.get(rule.field);
                if(x==null||y==null||!rule.domain.contains(x)||!rule.domain.contains(y)){
                    lines.add("OMITTED "+label+" (missing field or unapproved value)");continue;
                }
                if(x.equals(y)){lines.add("UNCHANGED "+label);continue;}
                if(proposals.computeIfAbsent(name,k->new LinkedHashMap<>()).putIfAbsent(rule.field,x)!=null)
                    throw new IOException("Repeated mapping "+label);
                lines.add("PROPOSED "+label+" "+y+" → "+x);
            }
            for(var proposal:proposals.entrySet()){
                String name=proposal.getKey();
                var b=capture(dest.root.resolve(name));
                var doc=parse(name,b.text);
                var expected=new LinkedHashMap<>(doc.values);
                expected.putAll(proposal.getValue());
                String replacement=doc.edit(proposal.getValue());
                if(!parse(name,replacement).values.equals(expected))throw new IOException("Unexpected edit");
                edits.add(new SettingsWrite.Edit(dest.root,target.parent,name,b.parent,b.stamp,b.text,replacement));
            }
        }
        lines.add("OMITTED all unlisted fields and documents. Unknown destination data stays in place.");
        validate(Map.of(),Set.of());
    }
    static SettingsTransfer preview(Side source,List<Side> destinations,SettingsCopy.Guard guard)throws IOException{
        return new SettingsTransfer(source,List.copyOf(destinations),APPROVED,guard);
    }
    // Package-private injection for the separately compiled synthetic caller. No discovery or config loading.
    static SettingsTransfer plan(Side source,List<Side> destinations,List<Mapping> policy,SettingsCopy.Guard guard)throws IOException{
        var mappings=List.copyOf(policy);
        if(mappings.stream().anyMatch(m->!m.fromVersion.startsWith("fixture-")||!m.toVersion.startsWith("fixture-")))
            throw new IOException("Only explicitly synthetic policy injection is available");
        return new SettingsTransfer(source,List.copyOf(destinations),mappings,guard);
    }
    String review(){return String.join("\n",lines);}
    int changedDocuments(){return edits.size();}
    private void validate(Map<Path,PinnedDirectory.Stamp> installed,Set<Path> archives)throws IOException{
        SettingsCopy.uninterrupted();
        guard.check();
        for(var b:snapshots.values())b.check(installed.get(b.path));
        guard.check();
    }
    synchronized SettingsWrite.Result apply(SettingsWrite.Hook hook)throws IOException{
        if(consumed||edits.isEmpty())throw new IOException("No unused eligible transfer");
        consumed=true;
        return SettingsWrite.apply(edits,this::validate,hook);
    }
}
