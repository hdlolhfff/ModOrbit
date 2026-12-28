import java.util.*;

// Release data versions from the mcmeta release index. Check against the
// selected Fabric registration as well as the destination's options header.
final class PresetVersions {
    private static final Map<String,Integer> VERSIONS=new LinkedHashMap<>();
    static {
        releases("1.16",2566,2567,2578,2580,2584,2586);
        releases("1.17",2724,2730);
        releases("1.18",2860,2865,2975);
        releases("1.19",3105,3117,3120,3218,3337);
        releases("1.20",3463,3465,3578,3698,3700,3837,3839);
        releases("1.21",3953,3955,4080,4082,4189,4325,4435,4438,4440,4554,4556,4671);
        releases("26.1",4786,4788,4790);
        releases("26.2",4903);
        releases("26.3",5023);
        releases("26.4",5136,5141);
    }
    private static void releases(String base,int... versions){
        for(int i=0;i<versions.length;i++)VERSIONS.put(base+(i==0?"":"."+i),versions[i]);
    }
    static String game(String id)throws java.io.IOException{
        for(var e:VERSIONS.entrySet())if(e.getValue().toString().equals(id))return e.getKey();
        throw new java.io.IOException("Unknown options.txt version. Launch the pack once, then close Minecraft.");
    }
    static int id(String game){return VERSIONS.getOrDefault(game,-1);}
    static boolean destination(Target t){
        return t!=null&&t.root()!=null&&t.root().equals(t.hotbarRoot())&&id(t.game())>0;
    }
    static int since(String key){
        return switch(key){
            case "entityDistanceScaling" -> 2567;
            case "hideMatchedNames" -> 2584;
            case "screenEffectScale","fovEffectScale" -> 2578;
            case "darkMojangStudiosBackground" -> 2724;
            case "simulationDistance","hideLightningFlashes","directionalAudio" -> 2860;
            case "darknessEffectScale" -> 3105;
            case "onlyShowSecureChat","allowServerListing" -> 3117;
            case "operatorItemsTab" -> 3218;
            case "damageTiltStrength","glintSpeed","glintStrength","highContrast","notificationDisplayTime" -> 3337;
            case "narratorHotkey" -> 3578;
            case "hideSplashTexts" -> 3698;
            case "menuBackgroundBlurriness" -> 3837;
            case "highContrastBlockOutline","inactivityFpsLimit","rotateWithMinecart" -> 4080;
            case "cloudRange","musicFrequency" -> 4435;
            case "sprintWindow","toggleAttack","toggleUse" -> 4554;
            case "chunkSectionFadeInTime","cutoutLeaves","weatherRadius","vignette","improvedTransparency",
                 "maxAnisotropyBit","textureFiltering","musicToast" -> 4671;
            case "exclusiveFullscreen","macFullscreenMenuVisibility","ctrlClickEmulatesRightClick","quitShortcuts" -> 4786;
            case "preferredGraphicsBackend" -> 4903;
            case "improvedFog" -> 5136;
            default -> 2566;
        };
    }
    static String first(String key){
        if(key.equals("vignette")||key.equals("cutoutLeaves"))return "1.21.11+ or older Sodium";
        if(key.equals("musicToast"))return "Where present";
        if(key.equals("key_key.worldeditcui.clear"))return "WorldEditCUI";
        int since=since(key);
        if(since==2566)return "Where present";
        for(var pair:VERSIONS.entrySet())if(pair.getValue()==since)return pair.getKey()+"+";
        return "Existing key";
    }
}
