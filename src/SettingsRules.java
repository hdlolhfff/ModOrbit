import java.util.*;
import java.util.function.Predicate;

// Pure planner. No paths supplied by a game file ever become filesystem paths.
final class SettingsRules {
    static final String OPTIONS="options.txt", KEYS="config/minecraft-keybinds.json";
    static final Map<String,String> VERSIONS=Map.of("26.4.1","5141","1.21.11","4671","1.20.1","3465");
    record Profile(String game,Map<String,String> mods,Map<String,String> files,boolean shared){
        Profile(String game,Map<String,String> mods,Map<String,String> files){this(game,mods,files,false);}
        Profile{mods=Map.copyOf(mods);files=Map.copyOf(files);}
        public String toString(){return "Profile["+game+", "+files.size()+" documents]";}
    }
    record Report(Map<String,String> edits,List<String> rows){
        public String toString(){return "Comparison["+edits.size()+" documents, "+rows.size()+" rows]";}
    }
    record Rule(String group,Predicate<String> valid){}
    static final Predicate<String> BOOL=s->s.equals("true")||s.equals("false");
    static Predicate<String> number(double min,double max,boolean integer){
        return s->{
            if(s.length()>32||!s.matches(integer?"-?(?:0|[1-9][0-9]*)":"-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]{1,2})?"))return false;
            double n=Double.parseDouble(s);
            return n>=min&&n<=max;
        };
    }
    static final Map<String,Rule> vanilla=new LinkedHashMap<>();
    static void add(String group,Predicate<String> valid,String names){
        for(String name:names.split(" "))vanilla.put(name,new Rule(group,valid));
    }
    static final Predicate<String> UNIT=number(0,1,false);
    static {
        add("Video",BOOL,"enableVsync bobView viewBobbing entityShadows distortionEffects hideLightningFlashes");
        add("Video",number(2,32,true),"renderDistance simulationDistance");
        add("Video",number(0,8,true),"guiScale");
        add("Video",number(-1,1,false),"fov");
        add("Video",UNIT,"gamma screenEffectScale fovEffectScale darknessEffectScale");
        add("Performance",number(10,260,true).and(s->Integer.parseInt(s)%10==0),"maxFps");
        add("Performance",number(0,2,true),"prioritizeChunkUpdates");
        add("Quality",number(0,4,true),"mipmapLevels");
        add("Quality",number(0,2,true),"particles");
        add("Quality",number(0.5,5,false),"entityDistanceScaling");
        add("Quality",number(0,7,true),"biomeBlendRadius");
        add("Quality",BOOL,"ao");
        add("Sound",BOOL,"showSubtitles directionalAudio");
        for(String category:"master music record weather block hostile neutral player ambient voice ui".split(" "))
            add("Sound",UNIT,"soundCategory_"+category);
        add("Controls",UNIT,"mouseSensitivity");
        add("Controls",number(0.01,10,false),"mouseWheelSensitivity");
        add("Controls",BOOL,"invertYMouse discrete_mouse_scroll autoJump toggleCrouch toggleSprint touchscreen");
        add("Chat",UNIT,"chatOpacity chatScale chatWidth chatHeightFocused chatHeightUnfocused chatLineSpacing");
        add("Chat",BOOL,"chatColors reducedDebugInfo");
        add("Accessibility",BOOL,"highContrast narratorHotkey hideSplashTexts");
        add("Accessibility",UNIT,"textBackgroundOpacity panoramaScrollSpeed damageTiltStrength");
        add("Interface",BOOL,"advancedItemTooltips showAutosaveIndicator forceUnicodeFont");
        add("Skin",BOOL,"modelPart_cape modelPart_jacket modelPart_left_sleeve modelPart_right_sleeve modelPart_left_pants_leg modelPart_right_pants_leg modelPart_hat");
        add("Interface",s->Set.of("left","right").contains(s),"mainHand");
    }
    // Comparison candidates only; Minecraft dependency checks happen during inventory.
    record Adapter(String mod,Map<String,String> releases,Map<String,Predicate<String>> fields){}
    static final Map<String,Adapter> adapters=new LinkedHashMap<>();
    static void bools(String name,String mod,String versions,String fields){
        var rules=new LinkedHashMap<String,Predicate<String>>();
        for(String field:fields.split(" "))rules.put(field,BOOL);
        String[] v=versions.split(" ");
        var releases=new LinkedHashMap<String,String>();
        releases.put("26.4.1",v[0]);
        releases.put("1.21.11",v.length==1?v[0]:v[1]);
        if(v.length==3)releases.put("1.20.1",v[2]);
        adapters.put("config/"+name+".json",new Adapter(mod,Map.copyOf(releases),rules));
    }
    static {
        bools("continuity","continuity","3.0.1 3.0.1-beta.1 3.0.0",
            "/connected_textures /emissive_textures /custom_block_layers");
        bools("sodium-options","sodium","0.9.4 0.8.15 0.5.12-beta.2",
            "/quality/enable_vignette /quality/enable_clouds /performance/use_block_face_culling "+
            "/performance/use_fog_occlusion /performance/use_entity_culling /performance/animate_only_visible_textures "+
            "/performance/use_compact_vertex_format /performance/use_spherical_render_fog");
        var quality=adapters.get("config/sodium-options.json").fields;
        for(String field:List.of("/quality/weather_quality","/quality/leaves_quality"))
            quality.put(field,s->Set.of("\"DEFAULT\"","\"FAST\"","\"FANCY\"").contains(s));
        bools("sodium-extra-options","sodium-extra","0.9.10+mc26.4.1 0.9.6+mc1.21.11 0.5.9+mc1.20.1",
            "/extra_settings/show_fps /extra_settings/show_f_p_s_extended /extra_settings/show_coords "+
            "/animation_settings/animation /animation_settings/water /animation_settings/lava "+
            "/animation_settings/fire /animation_settings/portal /particle_settings/particles "+
            "/detail_settings/clouds /detail_settings/rain_snow /render_settings/fog");
        bools("oneconfig","oneconfig","1.13.0","/showOptionActionButtons");
        bools("polydium","polydium","1.5.0","/preciseFrameLimiter");
        bools("soundtweaks","soundtweaks","1.0.4","/enabled");
    }
    static List<String> files(){
        var paths=new ArrayList<>(List.of(OPTIONS,KEYS));
        paths.addAll(adapters.keySet());
        return paths;
    }
    private final List<String> rows=new ArrayList<>();
    private final Map<String,String> edits=new LinkedHashMap<>();
    private final Profile source,dest;
    private final Set<String> owned;
    SettingsRules(Profile source,Profile dest,Set<String> owned){
        this.source=source;this.dest=dest;this.owned=owned;
    }
    private void row(String status,String field,String detail){
        rows.add(status+"  "+field+"  —  "+detail);
    }
    private static String release(Profile p,String mod){
        return p.mods.getOrDefault(mod,"");
    }
    private boolean available(String path){
        if(owned.contains(path)){row("SKIP",path,"OneClient override");return false;}
        if(!source.files.containsKey(path)||!dest.files.containsKey(path)){
            row("SKIP",path,!source.files.containsKey(path)?"absent at source":"no destination baseline");
            return false;
        }
        return true;
    }
    private void compare(String field,String name,Predicate<String> valid,PreferenceDocument a,
                         PreferenceDocument b,Map<String,String> changes){
        String x=a.values.get(name),y=b.values.get(name);
        if(x==null&&y==null)return;
        if(x==null)row("KEEP",field,"destination only");
        else if(y==null)row("UNSUPPORTED",field,"source only");
        else if(!valid.test(x)||!valid.test(y))row("CONFLICT",field,"unexpected type or range");
        else if(x.equals(y))row("SKIP",field,"already matches");
        else{row("DIFFERENCE",field,y+" → "+x);changes.put(name,x);}
    }
    private void store(String path,PreferenceDocument b,Map<String,String> changes){
        if(changes.isEmpty())return;
        String updated=b.edit(changes);
        var verified=path.equals(OPTIONS)?PreferenceDocument.options(updated):PreferenceDocument.json(updated);
        var expected=new LinkedHashMap<>(b.values);
        expected.putAll(changes);
        if(!verified.values.equals(expected))throw new IllegalStateException("Merge verification failed");
        edits.put(path,updated);
    }
    private void mod(String path,Adapter adapter){
        if(source.shared||dest.shared){
            row("SKIP",path,"shared document has no verified mod provenance");
            return;
        }
        if(!available(path))return;
        String x=release(source,adapter.mod),y=release(dest,adapter.mod);
        if(x.isEmpty()||y.isEmpty()||!x.equals(adapter.releases.get(source.game))||!y.equals(adapter.releases.get(dest.game))){
            row("UNSUPPORTED",path,adapter.mod+" "+(x.isEmpty()?"missing or ambiguous":x)+" → "+
                (y.isEmpty()?"missing or ambiguous":y)+" (release pair not verified)");
            return;
        }
        row("COMPARE",path,adapter.mod+" "+x+" → "+y);
        PreferenceDocument a,b;
        try{
            a=PreferenceDocument.json(source.files.get(path));
            b=PreferenceDocument.json(dest.files.get(path));
        }catch(IllegalArgumentException e){row("CONFLICT",path,"invalid or duplicate JSON fields");return;}
        var changes=new LinkedHashMap<String,String>();
        var all=new TreeSet<>(a.values.keySet());all.addAll(b.values.keySet());
        adapter.fields.forEach((key,valid)->compare(path+" "+key,key,valid,a,b,changes));
        all.removeAll(adapter.fields.keySet());
        for(String key:List.of("/advanced/use_advanced_staging_buffers","/advanced/cpu_render_ahead_limit",
                "/extra_settings/coordinate_format","/extra_settings/reduce_resolution_on_mac",
                "/extra_settings/wayland_fullscreen_resolution","/glNvidiaBufferStorage","/backgroundVertexCopy",
                "/skyMainPass","/opaqueItemCutout","/framesInFlight")){
            if(all.remove(key))row("KEEP",path+" "+key,"device-specific or incompatible schema");
        }
        for(String key:all)excluded(path,key,a,b);
        if(a.values.isEmpty()&&b.values.isEmpty())row("SKIP",path,"no scalar preferences");
        store(path,b,changes);
    }

    static final Set<String> ACTIONS=Set.of(("forward back left right jump sneak sprint inventory swapOffhand "+
        "drop use attack pickItem chat playerlist command screenshot togglePerspective smoothCamera "+
        "fullscreen spectatorOutlines advancements saveToolbarActivator loadToolbarActivator "+
        "hotbar.1 hotbar.2 hotbar.3 hotbar.4 hotbar.5 hotbar.6 hotbar.7 hotbar.8 hotbar.9").split(" "));
    static boolean action(String key){
        return key.startsWith("key_key.")&&ACTIONS.contains(key.substring(8));
    }
    static boolean binding(String value){
        return value!=null&&value.matches("key\\.(mouse\\.(left|right|middle|[4-9])|keyboard\\.([a-z0-9]|f[1-9]|f1[0-9]|f2[0-5]|left\\.(shift|control|alt|win)|right\\.(shift|control|alt|win)|space|tab|enter|escape|backspace|delete|insert|home|end|page\\.(up|down)|up|down|left|right|grave\\.accent|minus|equal|period|comma|slash|semicolon|apostrophe|backslash|left\\.bracket|right\\.bracket|unknown))");
    }
    private void controls(PreferenceDocument a,PreferenceDocument b,Map<String,String> changes){
        if(source.shared||dest.shared){
            row("SKIP","Controls","shared binding and mirror provenance unknown");
            return;
        }
        PreferenceDocument left=null,right=null;
        boolean hasLeft=source.files.containsKey(KEYS)||source.mods.containsKey("oneconfig");
        boolean mirrored=dest.files.containsKey(KEYS)||dest.mods.containsKey("oneconfig");
        if(hasLeft||mirrored){
            if(hasLeft&&!validMirror(source)||mirrored&&(!validMirror(dest)||owned.contains(KEYS))){
                row("CONFLICT","Controls","unverified keybinding mirror; all bindings preserved");
                return;
            }
            try{
                if(hasLeft)left=PreferenceDocument.json(source.files.get(KEYS));
                if(mirrored)right=PreferenceDocument.json(dest.files.get(KEYS));
            }catch(IllegalArgumentException e){row("CONFLICT",KEYS,"malformed mirror; bindings preserved");return;}
        }
        if((left!=null&&!mirrorShape(left))||(right!=null&&!mirrorShape(right))){
            row("CONFLICT",KEYS,"unrecognized mirror structure, bindings preserved");
            return;
        }
        var candidates=new LinkedHashMap<String,String>();
        var keys=new TreeSet<>(a.values.keySet());keys.addAll(b.values.keySet());
        keys.removeIf(k->!k.startsWith("key_"));

        for(String k:keys){
            String x=a.values.get(k),y=b.values.get(k);
            boolean voice=k.equals("key_key.push_to_talk")&&release(source,"voicechat").equals("2.6.28")
                &&release(dest,"voicechat").equals("2.6.28");
            if(!action(k)&&!voice){
                if(k.equals("key_Icon Waypoint")&&binding(x)&&!x.equals(y)&&b.values.containsValue(x))
                    row("CONFLICT","Controls Icon Waypoint","unverified action and occupied binding");
                else if(Set.of("key_iris.keybind.reload","key_iris.keybind.shaderPackSelection",
                    "key_iris.keybind.toggleShaders","key_iris.keybind.wireframe","key_key.socialInteractions",
                    "key_key.friends","key_key.otherPlayers","key_key.debug.lightmapTexture",
                    "key_key.debug.improvedTransparency","key_key.push_to_talk","key_Icon Waypoint").contains(k))
                    row(x==null?"KEEP":"UNSUPPORTED","Controls "+k,x==null?"destination only":
                        y==null?"source only":"no verified mod binding adapter");
                else excluded(OPTIONS,k,a,b);
                continue;
            }
            String label="Controls "+k,mirror="/controls/"+k.substring(4);
            if(x==null){row("KEEP",label,"destination only");continue;}
            if(y==null){row("UNSUPPORTED",label,"source only");continue;}
            if(!binding(x)||!binding(y)||hasLeft&&!("\""+x+"\"").equals(left.values.get(mirror))
                ||mirrored&&!("\""+y+"\"").equals(right.values.get(mirror))){
                row("CONFLICT",label,"unknown binding or mirror disagreement");continue;
            }
            if(x.equals(y)){row("SKIP",label,"already matches");continue;}
            candidates.put(k,x);
        }

        // A rejected move may leave its old key occupied. Recompute to a fixed point.
        boolean removed;
        do{
            removed=false;
            var counts=new HashMap<String,Integer>();
            for(String k:keys)if(b.values.containsKey(k))
                counts.merge(candidates.getOrDefault(k,b.values.get(k)),1,Integer::sum);
            if(mirrored)for(var field:right.values.entrySet()){
                if(!field.getKey().startsWith("/controls/"))continue;
                String key="key_"+field.getKey().substring(10);
                if(!field.getValue().equals("\""+b.values.get(key)+"\"")){
                    String raw=field.getValue();
                    if(raw.startsWith("\""))counts.merge(Json.parse(raw).toString(),1,Integer::sum);
                }
            }
            for(String k:List.copyOf(candidates.keySet())){
                String v=candidates.get(k);
                if(!v.equals("key.keyboard.unknown")&&counts.get(v)>1){
                    candidates.remove(k);removed=true;row("CONFLICT","Controls "+k,"binding already occupied");
                }
            }
        }while(removed);
        var mirrorEdits=new LinkedHashMap<String,String>();
        for(var e:candidates.entrySet()){
            row("DIFFERENCE","Controls "+e.getKey(),b.values.get(e.getKey())+" → "+e.getValue()+(mirrored?" (both files)":""));
            changes.put(e.getKey(),e.getValue());
            mirrorEdits.put("/controls/"+e.getKey().substring(4),"\""+e.getValue()+"\"");
        }
        if(mirrored)store(KEYS,right,mirrorEdits);
    }
    private static boolean mirrorShape(PreferenceDocument doc){
        if(!doc.objects.contains("/controls"))return false;
        boolean found=false;
        for(String path:doc.emptyContainers.keySet())
            if(path.equals("/controls")||path.startsWith("/controls/"))return false;
        for(var entry:doc.values.entrySet()){
            String key=entry.getKey();
            if(key.equals("/controls"))return false;
            if(!key.startsWith("/controls/"))continue;
            String raw=entry.getValue();
            if(key.length()==10||key.indexOf('/',10)>=0||!raw.startsWith("\"")||
               !binding(Json.parse(raw).toString()))return false;
            found=true;
        }
        return found;
    }
    private static boolean validMirror(Profile p){
        return p.files.containsKey(KEYS)&&"1.13.0".equals(release(p,"oneconfig"))&&!p.game.equals("1.20.1");
    }
    // Unknown names may themselves contain identifiers. Use exact UTF-16
    // positions in the local document instead of printing arbitrary input.
    private static String location(PreferenceDocument d,String key){
        var spans=d.spans.get(key);
        if(spans==null)return "absent";
        return spans.stream().map(v->Integer.toString(v.start())).toList().toString();
    }
    private void excluded(String path,String key,PreferenceDocument a,PreferenceDocument b){
        row("UNSUPPORTED",path,"unreviewed scalar, source offsets "+location(a,key)+
            ", destination offsets "+location(b,key));
    }
    private void inventory(Profile p,String side){
        for(String path:files()){
            String text=p.files.get(path);
            if(text==null){row("SKIP",side+" "+path,"absent");continue;}
            PreferenceDocument doc;
            try{doc=path.equals(OPTIONS)?PreferenceDocument.options(text):PreferenceDocument.json(text);}
            catch(IllegalArgumentException invalid){
                row("CONFLICT",side+" "+path,"cannot inventory individual fields safely");
                continue;
            }
            String reason=owned.contains(path)?"protected by OneClient":"read only";
            for(var item:doc.spans.entrySet()){
                String key=item.getKey();
                String label="unreviewed field";
                if(path.equals(OPTIONS)&&(vanilla.containsKey(key)||action(key)||key.equals("version")))label=key;
                if(adapters.containsKey(path)&&adapters.get(path).fields.containsKey(key))label=key;
                if(path.equals(KEYS)&&key.startsWith("/controls/")&&action("key_"+key.substring(10)))label=key;
                for(var span:item.getValue())
                    row("SKIP",side+" "+path+" @"+span.start()+" "+label,reason);
            }
            for(int offset:doc.emptyContainers.values())
                row("UNSUPPORTED",side+" "+path+" @"+offset,"empty container preserved");
        }
    }
    private static final Set<String> CROSS_VERSION=Set.of("renderDistance","simulationDistance","mipmapLevels",
        "soundCategory_master","soundCategory_music","soundCategory_record","soundCategory_weather",
        "soundCategory_block","soundCategory_hostile","soundCategory_neutral","soundCategory_player",
        "soundCategory_ambient","soundCategory_voice");
    Report plan(){
        rows.clear();edits.clear();
        rows.add("Positions are zero-based UTF-16 offsets. All fields stay in place. Differences below are hypothetical.");
        inventory(source,"SOURCE");
        inventory(dest,"DESTINATION");
        if(!available(OPTIONS))return new Report(Map.of(),List.copyOf(rows));
        PreferenceDocument a,b;
        try{
            a=PreferenceDocument.options(source.files.get(OPTIONS));
            b=PreferenceDocument.options(dest.files.get(OPTIONS));
        }catch(IllegalArgumentException e){
            row("CONFLICT",OPTIONS,"malformed file or inconsistent duplicates; target blocked");
            return new Report(Map.of(),List.copyOf(rows));
        }
        if(!VERSIONS.containsKey(source.game)||!VERSIONS.containsKey(dest.game)
            ||!VERSIONS.get(source.game).equals(a.values.get("version"))
            ||!VERSIONS.get(dest.game).equals(b.values.get("version"))){
            row("UNSUPPORTED",OPTIONS,"unknown version or DataVersion mismatch; target blocked");
            return new Report(Map.of(),List.copyOf(rows));
        }
        if(!a.duplicates.isEmpty()||!b.duplicates.isEmpty())row("KEEP",OPTIONS,"consistent duplicate layout retained");
        var changes=new LinkedHashMap<String,String>();
        vanilla.forEach((k,r)->{
            if(!source.game.equals(dest.game)&&!CROSS_VERSION.contains(k)){
                if(a.values.containsKey(k)||b.values.containsKey(k))
                    row("UNSUPPORTED",r.group+" "+k,"cross-version semantics unverified, "+
                        (a.values.get(k)==null?"destination only":b.values.get(k)==null?"source only":
                            a.values.get(k).equals(b.values.get(k))?"same representation":"different representations"));
            }else compare(r.group+" "+k,k,r.valid,a,b,changes);
        });
        var other=new TreeSet<>(a.values.keySet());other.addAll(b.values.keySet());
        other.removeAll(vanilla.keySet());other.removeIf(k->k.startsWith("key_"));
        for(String name:List.of("version","resourcePacks","incompatibleResourcePacks","oneconfig_legacy_resourcePacks",
            "soundDevice","fullscreen","exclusiveFullscreen","fullscreenResolution","preferredGraphicsBackend",
            "overrideWidth","overrideHeight","rawMouseInput","preferDXGIPresent","macFullscreenMenuVisibility",
            "graphicsMode","improvedFog","debugGuiScale","polydiumCwbSync","lang","sharePresence")){
            if(other.remove(name))row("KEEP",name,"version, pack, platform or unverified preference");
        }
        for(String key:other)excluded(OPTIONS,key,a,b);
        controls(a,b,changes);
        store(OPTIONS,b,changes);
        adapters.forEach(this::mod);
        return new Report(Collections.unmodifiableMap(new LinkedHashMap<>(edits)),List.copyOf(rows));
    }
}
