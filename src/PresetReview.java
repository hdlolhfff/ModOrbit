import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

final class PresetReview {
    private static final String FILE=SettingsRules.OPTIONS;
    enum State {
        CHANGE("Available"), SAME("Matches"), ABSENT("Missing key"), INVALID("Unknown format"),
        DUPLICATE("Ambiguous key"), UNSUPPORTED("Other version"), PROTECTED("Protected"),
        NO_MOD("Mod unavailable"), MISSING("Missing file"), PROFILE("Profile unclear"), INFO("View only");
        final String label;
        State(String label){this.label=label;}
    }
    private record Field(String file,String key,String before,String after) {
        String current(){return key.equals("soundDevice")&&!before.equals("\"\"")?"Custom device":before;}
        String proposed(){return after.isEmpty()?"Use current mode":after;}
        public String toString(){return key;}
    }
    record Line(int index,Target target,PersonalPreset.Item item,State state,List<Field> fields){
        String label(){return target.game()+"  #"+target.clusterId();}
        String current(){return fields.isEmpty()?"—":fields.size()==1?fields.getFirst().current():"Multiple fields";}
        String proposal(){return state!=State.CHANGE?"—":fields.size()==1?fields.getFirst().proposed():item.shown();}
        String location(){
            if(fields.isEmpty())return item.file()+"   "+item.key();
            return fields.getFirst().file+"   "+fields.getFirst().key+(fields.size()>1?"   + "+(fields.size()-1):"");
        }
    }
    private final List<Destination> destinations;
    final List<Line> rows;
    final List<String> notices;
    private boolean used;
    private PresetReview(List<Destination> destinations,List<Line> rows,List<String> notices){
        this.notices=List.copyOf(notices);
        this.destinations=List.copyOf(destinations);
        this.rows=List.copyOf(rows);
    }
    private static boolean same(String a,String b){
        if(a.equals(b))return true;
        if(a.length()>32||!a.matches("-?[0-9.]+([eE][+-]?[0-9]{1,2})?")||!b.matches("-?[0-9.]+"))return false;
        return new BigDecimal(a).compareTo(new BigDecimal(b))==0;
    }
    private static final class Destination {
        final SettingsInventory inventory;
        final UpdateOwnership owner;
        final Map<String,PreferenceDocument> docs=new HashMap<>();
        final Map<String,Integer> counts=new HashMap<>();
        final Target t;
        Destination(Target t,Path confirmed)throws IOException{
            this.t=t;
            inventory=SettingsInventory.forPreset(t,confirmed);
            owner=UpdateOwnership.preview(t);
            if(!owner.linkedPackHash().isBlank()||!owner.packWants().isEmpty())
                throw new IOException("Settings may be managed by a modpack.");
            for(var f:inventory.files.entrySet())try{
                docs.put(f.getKey(),PresetFiles.parse(f.getKey(),f.getValue()));
            }catch(IllegalArgumentException malformed){
                if(f.getKey().equals(FILE))throw new IOException("Malformed or conflicting options.txt.",malformed);
            }
            var d=docs.get(FILE);
            for(var field:d.spans.entrySet())
                counts.merge(field.getKey().strip().toLowerCase(Locale.ROOT),field.getValue().size(),Integer::sum);
            if(counts.getOrDefault("version",0)!=1||
               !Integer.toString(PresetVersions.id(t.game())).equals(d.values.get("version")))
                throw new IOException("Missing, ambiguous or mismatched options version.");
        }
        void verify(Map<Path,PinnedDirectory.Stamp> installed,Set<Path> archives)throws IOException{
            inventory.verifyDuringWrite(installed,archives);
            if(!owner.equals(UpdateOwnership.preview(t)))throw SettingsInventory.drift();
        }
        boolean mod(String id){return !inventory.mods.getOrDefault(id,"").isBlank();}
        State gate(String file){
            if(file.equals(FILE))return null;
            if(PresetFiles.POLY.contains(file)&&inventory.profileFolder==null)return State.PROFILE;
            String path=PresetFiles.path(file,inventory);
            if(inventory.owned.contains(path)||inventory.owned.contains("config/"+file))return State.PROTECTED;
            if(!mod(PresetFiles.owner(file))||PresetFiles.POLY.contains(file)&&!mod("oneconfig"))return State.NO_MOD;
            if(!inventory.files.containsKey(path))return State.MISSING;
            if(!docs.containsKey(path))return State.INVALID;
            return null;
        }
        State binding(String path,String key,List<Field> fields){
            var d=docs.get(path);
            if(!d.objects.contains(key))return State.ABSENT;
            if(!"\"org.polyfrost.oneconfig.api.ui.v1.keybind.OneConfigKeybind\"".equals(d.values.get(key+"/class")))
                return State.INVALID;
            for(String k:d.values.keySet())if(k.startsWith(key+"/")){
                String leaf=k.substring(key.length()+1),before=d.values.get(k);
                if(leaf.equals("class"))continue;
                if(leaf.equals("keyCodes")||leaf.equals("mouseBtns")){
                    if(!PresetFiles.bindingArray(before))return State.INVALID;
                    if(!before.matches("\\[\\s*\\]"))fields.add(new Field(path,k,before,"[]"));
                }else if(leaf.equals("mods")||leaf.equals("durationNanos")){
                    if(!before.matches("-?[0-9]{1,19}"))return State.INVALID;
                    if(!before.equals("0"))fields.add(new Field(path,k,before,"0"));
                }else return State.INVALID;
            }
            return fields.isEmpty()?State.SAME:State.CHANGE;
        }
        State control(String key,String before,String after,List<Field> fields){
            if(key.equals("key_key.worldeditcui.clear")&&!mod("worldeditcui"))return State.NO_MOD;
            if(inventory.mods.containsKey("oneconfig")){
                String file=PresetFiles.MIRROR;
                if(!mod("oneconfig")||inventory.profileFolder==null)return State.PROFILE;
                String path=inventory.profileControls?PresetFiles.path(file,inventory):"config/"+file;
                if(inventory.owned.contains(path)||inventory.owned.contains("config/"+file))return State.PROTECTED;
                var mirror=docs.get(path);
                if(mirror==null)return State.PROFILE;
                String k="/controls/"+key.substring(4);
                if(!("\""+before+"\"").equals(mirror.values.get(k)))return State.PROFILE;
                fields.add(new Field(path,k,"\""+before+"\"","\""+after+"\""));
            }
            return State.CHANGE;
        }
        State plan(PersonalPreset.Item item,List<Field> fields){
            String file=item.file(),key=item.key(),after=item.value();
            Predicate<String> valid=item.valid();
            if(key.isEmpty())return State.INFO;
            int version=PresetVersions.id(t.game());
            var vanilla=docs.get(FILE);
            if(key.equals("vignette")&&version<4671){
                file=PresetFiles.SODIUM;key="/quality/enable_vignette";
            }else if(key.equals("cutoutLeaves")&&version<4671){
                file=PresetFiles.SODIUM;key="/quality/leaves_quality";
                after="\"FANCY\"";valid=Set.of("\"FAST\"","\"FANCY\"","\"DEFAULT\"")::contains;
            }else if(key.equals("musicToast")&&version>=4435&&!vanilla.values.containsKey(key)&&vanilla.values.containsKey("showNowPlayingToast")){
                key="showNowPlayingToast";after="true";valid=SettingsRules.BOOL;
            }else if(!item.available(t.game()))return State.UNSUPPORTED;
            State issue=gate(file);
            if(issue!=null)return issue;
            String path=PresetFiles.path(file,inventory);
            var doc=docs.get(path);
            if(file.equals("polyplus.json"))return binding(path,key,fields);
            if(file.equals("polyplus-lobby.json")&&doc.objects.contains(key)){
                String expected=switch(key){
                    case "/lobbyTime"->"lobby.LobbyTime";
                    case "/clockFormat"->"gui.widgets.ClockFormat";
                    case "/lobbyCaptureFrequency"->"lobby.LobbyCaptureFrequency";
                    default->"";
                };
                if(!("\"org.polyfrost.polyplus.client."+expected+"\"").equals(doc.values.get(key+"/class")))
                    return State.INVALID;
                key+="/value";
            }
            if(key.equals("/performance/chunk_build_defer_mode")&&!doc.values.containsKey(key)){
                String old="/performance/always_defer_chunk_updates";
                if(doc.values.containsKey(old)&&doc.values.containsKey(old+"_v2"))return State.DUPLICATE;
                key=doc.values.containsKey(old)?old:old+"_v2";after="true";valid=SettingsRules.BOOL;
            }
            if(file.equals(PresetFiles.LEAVES)){
                String snake=key.replaceAll("([A-Z])","_$1").toLowerCase(Locale.ROOT);
                if(!snake.equals(key)&&doc.values.containsKey(snake)){
                    if(doc.values.containsKey(key))return State.DUPLICATE;
                    key=snake;
                }
            }
            String before=doc.values.get(key);
            if(before==null)return key.equals("fullscreenResolution")?State.SAME:State.ABSENT;
            if(doc==vanilla&&counts.getOrDefault(key.toLowerCase(Locale.ROOT),0)!=1)return State.DUPLICATE;
            if(key.equals("ao")&&version<3218&&Set.of("0","1","2").contains(before)){
                after="2";valid=Set.of("0","1","2")::contains;
            }
            if(key.equals("renderClouds")){
                if(Set.of("false","true","fast").contains(before)){
                    after="true";valid=Set.of("false","true","fast")::contains;
                }else valid=Set.of("\"false\"","\"true\"","\"fast\"")::contains;
            }
            if(key.equals("soundDevice")&&before.isEmpty())return State.SAME;
            if(!valid.test(before)||!after.isEmpty()&&!valid.test(after))return State.INVALID;
            if(key.startsWith("key_key.")&&!same(before,after)){
                State result=control(key,before,after,fields);
                if(result!=State.CHANGE)return result;
            }
            fields.add(new Field(path,key,before,after));
            return same(before,after)?State.SAME:State.CHANGE;
        }
        void addRows(List<Line> rows){
            for(var item:PersonalPreset.ITEMS){
                var fields=new ArrayList<Field>();
                State state=plan(item,fields);
                rows.add(new Line(rows.size(),t,item,state,state==State.CHANGE||state==State.SAME?List.copyOf(fields):List.of()));
            }
        }
    }
    static PresetReview open(List<Target> targets)throws IOException{return open(targets,null);}
    static PresetReview open(List<Target> targets,Path confirmed)throws IOException{
        PinnedDirectory.supported();
        SettingsInventory.requireGameClosed();
        if(targets.isEmpty())throw new IOException("Choose at least one destination.");
        var ids=new HashSet<String>();
        var physical=new HashSet<PinnedDirectory.Id>();
        var rows=new ArrayList<Line>();
        var destinations=new ArrayList<Destination>();
        var notices=new ArrayList<String>();
        for(var t:targets){
            SettingsIdentity.eligible(t);
            if(!t.oneClientData().equals(targets.getFirst().oneClientData())||!ids.add(t.clusterId()))
                throw new IOException("Choose distinct instances from the same OneClient folder.");
            Destination dest;
            try{dest=new Destination(t,confirmed);
                if(confirmed!=null&&!confirmed.equals(dest.inventory.game))throw SettingsInventory.drift();}
            catch(IOException e){
                SettingsCopy.uninterrupted();
                notices.add(t.game()+" #"+t.clusterId()+" — skipped. "+SettingsIdentity.display(String.valueOf(e.getMessage())));
                continue;
            }
            if(!dest.inventory.modWarning.isEmpty())
                notices.add(t.game()+" #"+t.clusterId()+" — "+SettingsIdentity.display(dest.inventory.modWarning));
            if(!physical.add(dest.inventory.directories.get(t.root())))throw new IOException("Repeated destination directory.");
            dest.addRows(rows);
            destinations.add(dest);
        }
        for(var d:destinations)d.verify(Map.of(),Set.of());
        SettingsInventory.requireGameClosed();
        return new PresetReview(destinations,rows,notices);
    }
    String summary(Set<Integer> selected)throws IOException{
        var out=new StringBuilder();
        int count=0;
        for(var dest:destinations){
            StringBuilder diff=new StringBuilder();
            for(var row:rows)if(selected.contains(row.index)&&dest.t.equals(row.target)){
                if(row.state!=State.CHANGE||row.fields.isEmpty())throw SettingsInventory.drift();
                count++;
                diff.append(row.item.setting()).append("    ").append(row.item.shown()).append('\n');
                for(var f:row.fields)diff.append("    ").append(f.file).append("   ").append(f.key)
                    .append("   ").append(f.current()).append(" → ").append(f.proposed()).append('\n');
            }
            if(!diff.isEmpty())out.append(dest.inventory.identity()).append("\n\n").append(diff).append('\n');
        }
        if(count==0||count!=selected.size())throw new IOException("Choose available settings from this preview.");
        return out.toString();
    }
    synchronized SettingsWrite.Result save(Set<Integer> requested)throws IOException{
        if(used)throw new IOException("Preview again.");
        used=true;
        var selected=Set.copyOf(requested);
        summary(selected);
        var edits=new ArrayList<SettingsWrite.Edit>();
        var changing=new ArrayList<Destination>();
        for(var d:destinations){
            var state=d.inventory;
            var grouped=new LinkedHashMap<String,Map<String,String>>();
            for(var row:rows)if(d.t.equals(row.target)&&selected.contains(row.index)){
                var expected=new ArrayList<Field>();
                if(d.plan(row.item,expected)!=State.CHANGE||!expected.equals(row.fields))throw SettingsInventory.drift();
                for(var f:expected)if(grouped.computeIfAbsent(f.file,k->new LinkedHashMap<>()).putIfAbsent(f.key,f.after)!=null)
                    throw SettingsInventory.drift();
            }
            if(grouped.isEmpty())continue;
            for(var group:grouped.entrySet()){
                String file=group.getKey();
                var doc=d.docs.get(file);
                String result=PresetFiles.replace(file,doc,group.getValue());
                var path=state.game.resolve(file);
                edits.add(new SettingsWrite.Edit(state.game,state.directories.get(state.game),file,
                    state.directories.get(path.getParent()),state.watched.get(path),doc.text,result));
            }
            changing.add(d);
        }
        return SettingsWrite.apply(List.copyOf(edits),(installed,archives)->{
            for(var d:changing)d.verify(installed,archives);
            SettingsInventory.requireGameClosed();
        },(phase,index)->{
            if(phase.equals("intent"))SettingsInventory.requireGameClosed();
        });
    }
}
