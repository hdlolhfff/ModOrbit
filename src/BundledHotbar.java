import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Conversion is only for the embedded preset. Never interpret user-selected files
// as this schema. Preserve the nine rows and slot indexes even for missing items.
final class BundledHotbar {
    private final int version;
    private static final String MC="minecraft:";
    private BundledHotbar(int version){this.version=version;}
    private static final class Tags extends LinkedHashMap<String,Object>{
        String str(String key){return get(key) instanceof String s?s:"";}
        int number(String key){return get(key) instanceof Number n?n.intValue():0;}
        Tags child(String key){return get(key) instanceof Tags t?t:new Tags();}
        List<?> list(String key){return get(key) instanceof List<?> l?l:List.of();}
        void copy(String key,Tags from,String original){if(from.containsKey(original))put(key,from.get(original));}
        void add(String key,Collection<?> values){if(!values.isEmpty())put(key,values);}
        void add(String key,Tags value){if(!value.isEmpty())put(key,value);}
    }
    private static String key(String id){return id.startsWith(MC)?id.substring(MC.length()):id;}
    private static int length(DataInputStream in)throws IOException{
        int n=in.readInt();
        if(n<0||n>1_000_000)throw new IOException("Invalid preset array");
        return n;
    }
    private static Object read(DataInputStream in,int type,int depth)throws IOException{
        if(depth>100)throw new IOException("Preset nesting too deep");
        return switch(type){
            case 1->in.readByte(); case 2->in.readShort(); case 3->in.readInt(); case 4->in.readLong();
            case 5->in.readFloat(); case 6->in.readDouble();
            case 7->{var a=new byte[length(in)];in.readFully(a);yield a;}
            case 8->in.readUTF();
            case 9->{
                int sub=in.readUnsignedByte(),n=length(in);
                var items=new ArrayList<>(n);
                for(int i=0;i<n;i++)items.add(read(in,sub,depth+1));
                yield items;
            }
            case 10->{
                var tag=new Tags();
                for(int t;(t=in.readUnsignedByte())!=0;)tag.put(in.readUTF(),read(in,t,depth+1));
                yield tag;
            }
            case 11->{var a=new int[length(in)];for(int i=0;i<a.length;i++)a[i]=in.readInt();yield a;}
            case 12->{var a=new long[length(in)];for(int i=0;i<a.length;i++)a[i]=in.readLong();yield a;}
            default->throw new IOException("Invalid preset tag "+type);
        };
    }
    private static int type(Object value)throws IOException{
        return switch(value){
            case Byte b->1; case Short s->2; case Integer i->3; case Long l->4;
            case Float f->5; case Double d->6; case byte[] a->7; case String s->8;
            case List<?> l->9; case Tags t->10; case int[] a->11; case long[] a->12;
            default->throw new IOException("Unsupported preset data");
        };
    }
    private static void write(DataOutputStream out,Object value)throws IOException{
        switch(value){
            case Byte b->out.writeByte(b); case Short s->out.writeShort(s);
            case Integer i->out.writeInt(i); case Long l->out.writeLong(l);
            case Float f->out.writeFloat(f); case Double d->out.writeDouble(d);
            case byte[] a->{out.writeInt(a.length);out.write(a);}
            case String s->out.writeUTF(s);
            case List<?> l->{
                int sub=l.isEmpty()?0:type(l.getFirst());
                out.writeByte(sub);out.writeInt(l.size());
                for(Object v:l){
                    if(type(v)!=sub)throw new IOException("Mixed preset list");
                    write(out,v);
                }
            }
            case Tags t->{
                for(var e:t.entrySet()){
                    out.writeByte(type(e.getValue()));out.writeUTF(e.getKey());write(out,e.getValue());
                }
                out.writeByte(0);
            }
            case int[] a->{out.writeInt(a.length);for(int i:a)out.writeInt(i);}
            case long[] a->{out.writeInt(a.length);for(long i:a)out.writeLong(i);}
            default->throw new IOException("Unsupported preset data");
        }
    }
    static byte[] convert(byte[] original,int version)throws IOException{
        var in=new DataInputStream(new ByteArrayInputStream(original));
        if(in.readUnsignedByte()!=10||!in.readUTF().isEmpty())throw new IOException("Invalid hotbar header");
        var root=(Tags)read(in,10,0);
        if(root.number("DataVersion")!=4671||version<2566||version>=4671)
            throw new IOException("Unsupported conversion");
        var adapter=new BundledHotbar(version);
        for(int i=0;i<9;i++){
            String row=""+i;
            if(root.list(row).size()!=9)throw new IOException("Invalid row "+row);
            var slots=new ArrayList<Tags>();
            for(Object item:root.list(row))slots.add(adapter.stack((Tags)item));
            root.put(row,slots);
        }
        root.put("DataVersion",version);
        var buffer=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(buffer)){
            out.writeByte(10);out.writeUTF("");write(out,root);
        }
        return buffer.toByteArray();
    }

    private static String quote(String s){
        var b=new StringBuilder("\"");
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(c=='"'||c=='\\')b.append('\\');
            if(c<32)b.append(String.format("\\u%04x",(int)c));else b.append(c);
        }
        return b.append('"').toString();
    }
    // Older text components use JSON encoded as a single NBT string.
    private static String json(Object value){
        if(value instanceof String s)return quote(s);
        if(value instanceof Byte b)return b==0?"false":"true";
        if(value instanceof Tags t){
            if(t.size()==1&&t.containsKey(""))return json(t.get(""));
            var j=new StringJoiner(",","{","}");
            t.forEach((k,v)->j.add(quote(k)+":"+json(v)));
            return j.toString();
        }
        if(value instanceof List<?> l){
            var j=new StringJoiner(",","[","]");l.forEach(v->j.add(json(v)));return j.toString();
        }
        return value instanceof Number?value.toString():quote("");
    }
    private static String text(Object value){
        String s=json(value);
        if(s.length()<21000)return s;
        try{new DataOutputStream(OutputStream.nullOutputStream()).writeUTF(s);return s;}
        catch(IOException oversized){return quote("[Text exceeds this version’s limit]");}
    }
    private String itemName(String id){
        if(version<4080&&id.equals("red_bundle"))id="bundle";
        int since=switch(id){
            case "mace","breeze_spawn_egg"->3953;
            case "suspicious_sand"->3463;
            case "iron_golem_spawn_egg","snow_golem_spawn_egg","ender_dragon_spawn_egg","wither_spawn_egg"->3218;
            case "allay_spawn_egg","frog_spawn_egg","tadpole_spawn_egg","warden_spawn_egg","recovery_compass"->3105;
            case "axolotl_bucket","axolotl_spawn_egg","azalea","goat_spawn_egg","glow_squid_spawn_egg",
                "light","lightning_rod","sculk_sensor","bundle"->2724;
            case "piglin_brute_spawn_egg"->2578;
            default->2566;
        };
        return version<since?"":id;
    }
    private Tags stack(Tags source){
        var out=new Tags();
        String id=itemName(key(source.str("id")));
        if(id.isEmpty())return out;
        out.put("id",MC+id);
        int count=Math.clamp(source.number("count"),1,99);
        var c=new Tags();
        source.child("components").forEach((k,v)->c.put(key(k),v));
        if(version<3837){
            out.put("Count",(byte)count);
            out.add("tag",legacy(id,c));
        }else{
            out.put("count",count);
            var components=new Tags();
            modern(c).forEach((k,v)->components.put(MC+k,v));
            out.add("components",components);
        }
        return out;
    }
    private List<Tags> contents(Tags c,boolean old){
        var items=new ArrayList<Tags>();
        for(Object value:c.list("container")){
            var slot=(Tags)value;
            Tags child=stack(slot.child("item"));
            if(child.isEmpty())continue;
            if(old){child.put("Slot",(byte)slot.number("slot"));items.add(child);}
            else{var entry=new Tags();entry.put("slot",slot.number("slot"));entry.put("item",child);items.add(entry);}
        }
        return items;
    }
    private List<Tags> items(Tags c,String name){
        var items=new ArrayList<Tags>();
        for(Object obj:c.list(name)){
            var item=stack((Tags)obj);if(!item.isEmpty())items.add(item);
        }
        return items;
    }
    private Tags enchants(Tags source){
        var result=new Tags();
        source.forEach((id,level)->{
            String simple=key(id);
            if(version<3953&&Set.of("density","breach","wind_burst").contains(simple)||
               version<3105&&simple.equals("swift_sneak")||simple.equals("lunge"))return;
            if(version<3837&&simple.equals("sweeping_edge"))simple="sweeping";
            result.put(MC+simple,level);
        });
        return result;
    }
    private static final List<String> OPERATIONS=List.of("add_value","add_multiplied_base","add_multiplied_total");
    private List<Tags> attributes(Tags c){
        var result=new ArrayList<Tags>();
        for(Object v:c.list("attribute_modifiers")){
            var src=(Tags)v;
            String type=key(src.str("type"));
            if(version<3837&&!Set.of("armor","armor_toughness","attack_damage","attack_knockback",
                "attack_speed","knockback_resistance","luck","max_health","movement_speed").contains(type))continue;
            if(version<3953&&Set.of("mining_efficiency","oxygen_bonus","sneaking_speed","submerged_mining_speed",
                "sweeping_damage_ratio","water_movement_efficiency","burning_time","explosion_knockback_resistance").contains(type))continue;
            String prefix=switch(type){
                case "block_break_speed","block_interaction_range","entity_interaction_range","mining_efficiency",
                    "sneaking_speed","submerged_mining_speed","sweeping_damage_ratio"->"player.";
                default->"generic.";
            };
            String name=MC+(version<4080?prefix:"")+type;
            String label=src.str("id");
            var uuid=UUID.nameUUIDFromBytes((label+":"+name).getBytes(UTF_8));
            long a=uuid.getMostSignificantBits(),b=uuid.getLeastSignificantBits();
            int[] parts={(int)(a>>>32),(int)a,(int)(b>>>32),(int)b};
            var m=new Tags();
            if(version<3837){
                m.put("AttributeName",name);m.put("Name",label);m.put("UUID",parts);
                m.copy("Amount",src,"amount");m.put("Operation",OPERATIONS.indexOf(src.str("operation")));
                if(!src.str("slot").equals("any"))m.copy("Slot",src,"slot");
            }else{
                m.putAll(src);m.put("type",name);
                if(version<3953){m.remove("id");m.put("uuid",parts);m.put("name",label);}
            }
            result.add(m);
        }
        return result;
    }
    private static final List<String> EFFECTS=List.of("","speed","slowness","haste","mining_fatigue","strength",
        "instant_health","instant_damage","jump_boost","nausea","regeneration","resistance","fire_resistance",
        "water_breathing","invisibility","blindness","night_vision","hunger","weakness","poison","wither",
        "health_boost","absorption","saturation","glowing","levitation","luck","unluck","slow_falling",
        "conduit_power","dolphins_grace","bad_omen","hero_of_the_village","darkness");
    private void potion(Tags tag,Tags p){
        tag.copy("CustomPotionColor",p,"custom_color");
        if(p.containsKey("potion")||!p.list("custom_effects").isEmpty())
            tag.put("Potion",p.getOrDefault("potion","minecraft:water"));
        var effects=new ArrayList<Tags>();
        for(Object v:p.list("custom_effects")){
            Tags effect=(Tags)v;
            int id=EFFECTS.indexOf(key(effect.str("id")));
            if(id<=0||id==33&&version<3105)continue;
            if(version>=3578){effects.add(effect);continue;}
            var old=new Tags();
            old.put("Id",(byte)id);old.copy("Amplifier",effect,"amplifier");old.copy("Duration",effect,"duration");
            old.copy("Ambient",effect,"ambient");old.copy("ShowParticles",effect,"show_particles");old.copy("ShowIcon",effect,"show_icon");
            effects.add(old);
        }
        tag.add(version>=3578?"custom_potion_effects":"CustomPotionEffects",effects);
    }
    private static void firework(Tags tag,Tags source){
        var rockets=new Tags();rockets.copy("Flight",source,"flight_duration");
        var explosions=new ArrayList<Tags>();
        for(Object value:source.list("explosions")){
            Tags src=(Tags)value,burst=new Tags();
            burst.put("Type",(byte)Math.max(0,List.of("small_ball","large_ball","star","creeper","burst").indexOf(src.str("shape"))));
            burst.copy("Colors",src,"colors");burst.copy("FadeColors",src,"fade_colors");
            burst.copy("Flicker",src,"has_twinkle");burst.copy("Trail",src,"has_trail");explosions.add(burst);
        }
        rockets.add("Explosions",explosions);tag.add("Fireworks",rockets);
    }
    private Tags legacy(String id,Tags c){
        var tag=new Tags();
        tag.putAll(c.child("custom_data"));
        tag.copy("Damage",c,"damage");tag.copy("RepairCost",c,"repair_cost");tag.copy("map",c,"map_id");
        if(c.containsKey("unbreakable"))tag.put("Unbreakable",(byte)1);
        if(c.containsKey("tooltip_display"))tag.put("HideFlags",127);
        if(version>=3463&&!c.child("trim").str("material").equals("minecraft:resin"))tag.copy("Trim",c,"trim");
        tag.copy("BlockStateTag",c,"block_state");
        var display=new Tags();
        if(c.containsKey("custom_name"))display.put("Name",text(c.get("custom_name")));
        display.add("Lore",c.list("lore").stream().map(BundledHotbar::text).toList());
        display.copy("color",c,"dyed_color");display.copy("MapColor",c,"map_color");
        tag.add("display",display);
        for(String name:List.of("enchantments","stored_enchantments")){
            var list=new ArrayList<Tags>();
            enchants(c.child(name)).forEach((key,value)->{
                var e=new Tags();e.put("id",key);e.put("lvl",((Number)value).shortValue());list.add(e);
            });
            tag.add(name.equals("enchantments")?"Enchantments":"StoredEnchantments",list);
        }
        tag.add("AttributeModifiers",attributes(c));
        var floats=c.child("custom_model_data").list("floats");
        if(!floats.isEmpty())tag.put("CustomModelData",((Number)floats.getFirst()).intValue());
        potion(tag,c.child("potion_contents"));
        firework(tag,c.child("fireworks"));
        for(var pair:Map.of("entity_data","EntityTag","block_entity_data","BlockEntityTag").entrySet()){
            var data=c.child(pair.getKey());
            for(String key:List.of("CustomName","LastOutput"))if(data.containsKey(key))data.put(key,text(data.get(key)));
            tag.add(pair.getValue(),data);
        }
        var slots=contents(c,true);
        if(!slots.isEmpty()){
            var block=tag.child("BlockEntityTag");
            block.putIfAbsent("id",MC+(id.endsWith("shulker_box")?"shulker_box":id));
            block.put("Items",slots);tag.put("BlockEntityTag",block);
        }
        tag.add("Items",items(c,"bundle_contents"));
        var charged=items(c,"charged_projectiles");
        if(!charged.isEmpty()){tag.put("ChargedProjectiles",charged);tag.put("Charged",(byte)1);}
        var book=c.child("written_book_content");
        if(!book.isEmpty()){
            tag.copy("author",book,"author");tag.copy("resolved",book,"resolved");
            tag.put("title",book.get("title") instanceof Tags title?title.str("raw"):book.str("title"));
            tag.put("pages",book.list("pages").stream().map(p->text(p instanceof Tags t&&t.containsKey("raw")?t.get("raw"):p)).toList());
        }
        var profile=c.child("profile");
        if(!profile.isEmpty()){
            var skull=new Tags();skull.copy("Id",profile,"id");skull.copy("Name",profile,"name");
            var textures=new ArrayList<Tags>();
            for(Object value:profile.list("properties")){
                var prop=(Tags)value;
                if(!prop.str("name").equals("textures"))continue;
                var texture=new Tags();texture.copy("Value",prop,"value");texture.copy("Signature",prop,"signature");textures.add(texture);
            }
            var properties=new Tags();properties.add("textures",textures);skull.add("Properties",properties);
            tag.put("SkullOwner",skull);
        }
        return tag;
    }
    private Tags modern(Tags c){
        var out=new Tags();
        // Retain components with a stable representation in these releases.
        for(String name:List.of("custom_data","unbreakable","damage","repair_cost","custom_name","item_name",
            "lore","rarity","max_stack_size","enchantment_glint_override","block_state","block_entity_data",
            "entity_data","profile","map_id","map_color","fireworks","potion_contents","base_color","banner_patterns",
            "dyed_color","custom_model_data","bucket_entity_data","written_book_content","suspicious_stew_effects"))
            out.copy(name,c,name);
        if(version>=4189||!c.child("trim").str("material").equals("minecraft:resin"))out.copy("trim",c,"trim");
        if(version>=4080)for(String name:List.of("equippable","consumable","death_protection","glider","use_cooldown",
            "item_model","damage_resistant"))out.copy(name,c,name);
        out.add("container",contents(c,false));
        for(String n:List.of("bundle_contents","charged_projectiles"))out.add(n,items(c,n));
        boolean wrapped=version<4325;
        for(String name:List.of("enchantments","stored_enchantments")){
            var levels=enchants(c.child(name));
            if(levels.isEmpty())continue;
            if(wrapped){var wrapper=new Tags();wrapper.put("levels",levels);out.put(name,wrapper);}
            else out.put(name,levels);
        }
        var modifiers=attributes(c);
        if(!modifiers.isEmpty()){
            if(wrapped){var wrapper=new Tags();wrapper.put("modifiers",modifiers);out.put("attribute_modifiers",wrapper);}
            else out.put("attribute_modifiers",modifiers);
        }
        if(wrapped){
            for(String key:List.of("custom_name","item_name"))
                if(c.containsKey(key))out.put(key,text(c.get(key)));
            if(c.containsKey("lore"))out.put("lore",c.list("lore").stream().map(BundledHotbar::text).toList());
            if(c.containsKey("dyed_color")){
                var color=new Tags();color.put("rgb",c.number("dyed_color"));out.put("dyed_color",color);
            }
            for(var page:c.child("written_book_content").list("pages"))
                if(page instanceof Tags t&&t.containsKey("raw"))t.put("raw",text(t.get("raw")));
            if(c.child("tooltip_display").number("hide_tooltip")!=0)out.put("hide_tooltip",new Tags());
            if(version<4189){
                out.remove("custom_model_data");
                var floats=c.child("custom_model_data").list("floats");
                if(!floats.isEmpty())out.put("custom_model_data",((Number)floats.getFirst()).intValue());
            }
        }else out.copy("tooltip_display",c,"tooltip_display");
        return out;
    }
}
