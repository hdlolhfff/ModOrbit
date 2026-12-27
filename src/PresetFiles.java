import java.util.*;
import java.util.function.Predicate;

final class PresetFiles {
    static final String OPTIONS="options.txt", SODIUM="sodium-options.json", ANIM="animatica.properties",
        LEAVES="cull-fewer-leaves.toml", MIRROR="minecraft-keybinds.json";
    static final List<String> POLY=List.of("polyplus.json","polyplus-cosmetics.json","polyplus-lobby.json",
        "polyplus-screens.json","polyplus-mainmenu.json",MIRROR);
    static final List<String> CONFIG=List.of(SODIUM,ANIM,LEAVES);
    static final Predicate<String> RESOLUTION=s->s.matches("[0-9]{2,6}x[0-9]{2,6}(@[0-9]{1,4})?(:[0-9]{1,3})?");
    static boolean profileName(String name){
        return name.matches("[A-Za-z0-9_-][ A-Za-z0-9_.-]{0,79}")&&!name.endsWith(".")&&!name.endsWith(" ");
    }
    static boolean writable(String relative){
        String[] parts=relative.split("/",-1);
        return parts.length==2&&parts[0].equals("config")&&(CONFIG.contains(parts[1])||POLY.contains(parts[1]))||
            parts.length==3&&parts[0].equals("profiles")&&profileName(parts[1])&&POLY.contains(parts[2]);
    }
    static boolean bindingArray(String text){
        return text.length()<512&&text.matches("\\[\\s*(?:(?:-?[0-9]{1,9}|\"[a-zA-Z0-9_.:-]+\")\\s*,?\\s*)*\\]");
    }
    static String owner(String name){
        return switch(name){
            case SODIUM -> "sodium";
            case ANIM -> "animatica";
            case LEAVES -> "cull-fewer-leaves";
            case MIRROR -> "oneconfig";
            default -> "polyplus";
        };
    }
    static String path(String file,SettingsInventory s){
        if(file.equals(OPTIONS))return OPTIONS;
        return (POLY.contains(file)?s.profileFolder:"config")+"/"+file;
    }
    static PreferenceDocument parse(String path,String text){
        if(path.equals(OPTIONS))return PreferenceDocument.options(text);
        if(path.endsWith("/"+LEAVES))return PreferenceDocument.flat(text,true);
        if(path.endsWith("/"+ANIM))return PreferenceDocument.flat(text,false);
        return PreferenceDocument.json(text,path.endsWith("/polyplus.json"));
    }
    // "Current" is the absence of a saved, explicit video mode.
    static String replace(String path,PreferenceDocument d,Map<String,String> changes){
        var updates=new LinkedHashMap<>(changes);
        boolean reset=path.equals(OPTIONS)&&"".equals(updates.get("fullscreenResolution"));
        if(reset)updates.remove("fullscreenResolution");
        String text=d.edit(updates);
        if(reset)text=text.replaceFirst("(?m)^fullscreenResolution:[^\\r\\n]*(?:\\r?\\n|$)","");
        var expected=new LinkedHashMap<>(d.values);
        expected.putAll(updates);
        if(reset)expected.remove("fullscreenResolution");
        var result=parse(path,text);
        if(!result.values.equals(expected)||!result.duplicates.equals(d.duplicates))
            throw new IllegalArgumentException("Unexpected settings change");
        return text;
    }
}
