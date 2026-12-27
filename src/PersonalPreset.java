import java.util.*;
import java.util.function.Predicate;

// A personal, manually reviewed list of target literals. No directions are inferred
// from another instance's files, the comparison planner, or the displayed strings.
final class PersonalPreset {
    private PersonalPreset(){}
    record Item(String page,String setting,String shown,String note,String key,String value,
                Predicate<String> valid,String file) {
        boolean available(String game){
            return !key.isEmpty() && PresetVersions.id(game)>=PresetVersions.since(key);
        }
    }
    private static final Predicate<String> BOOL=SettingsRules.BOOL;
    private static final Predicate<String> UNIT=SettingsRules.UNIT;
    private static final Predicate<String> FOV=SettingsRules.number(-1,1,false);
    private static final Predicate<String> FPS=SettingsRules.number(10,260,true);
    private static final Predicate<String> MODE=Set.of("0","1","2")::contains;
    private static final Predicate<String> CLOUDS=SettingsRules.number(2,128,true);
    private static final Predicate<String> CHUNKS=SettingsRules.number(2,32,true);
    private static final Predicate<String> MIP=SettingsRules.number(0,4,true);
    private static final Predicate<String> DISTANCE=SettingsRules.number(0.5,5,false);
    private static final Predicate<String> SPRINT=SettingsRules.number(0,10,true);
    private static final Predicate<String> RADIUS=SettingsRules.number(3,10,true);
    private static final Predicate<String> FADE=SettingsRules.number(0,2,false);
    private static final Predicate<String> BLUR=SettingsRules.number(0,10,true);
    private static final Predicate<String> DELAY=SettingsRules.number(0,6,false);
    private static final Predicate<String> TOAST=SettingsRules.number(0.5,10,false);
    private static final class Page {
        final List<Item> items=new ArrayList<>();
        String title;
        void group(String title){this.title=title;}
        void show(String name,String shown,String reason){
            items.add(new Item(title,name,shown,reason,"","",s->false,""));
        }
        void option(String name,String shown,String key,String value,Predicate<String> valid){
            items.add(new Item(title,name,shown,PresetVersions.first(key),key,value,valid,SettingsRules.OPTIONS));
        }
        void mod(String name,String shown,String file,String key,String value,Predicate<String> valid){
            items.add(new Item(title,name,shown,file,key,value,valid,file));
        }
    }
    private static Predicate<String> allowed(String... values){return Set.of(values)::contains;}
    private static final Predicate<String> TOKEN=s->s.matches("\"[A-Za-z0-9_]+\"");
    private static final Predicate<String> DEVICE=s->s.length()<1024&&s.startsWith("\"")&&s.endsWith("\"")&&jsonString(s);
    private static boolean jsonString(String s){
        try{return Json.parse(s).value() instanceof String;}catch(RuntimeException bad){return false;}
    }
    static final List<Item> ITEMS=build();
    private static List<Item> build(){
        var p=new Page();
        p.group("Video · General");
        p.option("Field of view","Quake Pro","fov","1.0",FOV);
        p.option("Render distance","24 chunks","renderDistance","24",CHUNKS);
        p.option("Simulation distance","10 chunks","simulationDistance","10",CHUNKS);
        p.option("Brightness","Default","gamma","0.5",UNIT);
        p.option("GUI scale","4×","guiScale","4",SettingsRules.number(0,64,true));
        p.option("Fullscreen mode","Exclusive","exclusiveFullscreen","true",BOOL);
        p.option("Fullscreen resolution","Current","fullscreenResolution","",PresetFiles.RESOLUTION);
        p.option("VSync","On","enableVsync","true",BOOL);
        p.option("Max framerate","Unlimited","maxFps","260",FPS);
        p.option("View bobbing","On","bobView","true",BOOL);
        p.option("Attack indicator","Crosshair","attackIndicator","1",MODE);
        p.option("Autosave indicator","On","showAutosaveIndicator","true",BOOL);
        p.option("Graphics API","Prefer Vulkan","preferredGraphicsBackend","\"vulkan\"",TOKEN);
        p.option("Menu / Dock visibility","On","macFullscreenMenuVisibility","true",BOOL);

        p.group("Video · Quality");
        p.option("Improved fog","On (faded)","improvedFog","true",BOOL);
        p.option("Improved transparency","On (faded)","improvedTransparency","true",BOOL);
        p.option("Clouds","Fancy","renderClouds","\"true\"",TOKEN);
        p.option("Cloud distance","128 chunks","cloudRange","128",CLOUDS);
        p.option("Weather effect radius","10","weatherRadius","10",RADIUS);
        p.option("See-through leaves","On","cutoutLeaves","true",BOOL);
        p.option("Particles","Decreased","particles","1",MODE);
        p.option("Smooth lighting","On","ao","true",BOOL);
        p.option("Biome blend","9 × 9 blocks","biomeBlendRadius","4",SettingsRules.number(0,7,true));
        p.option("Entity distance","200%","entityDistanceScaling","2.0",DISTANCE);
        p.option("Entity shadows","Off","entityShadows","false",BOOL);
        p.option("Show vignette","On","vignette","true",BOOL);
        p.option("Chunk fade time","0.75 seconds","chunkSectionFadeInTime","0.75",FADE);
        p.option("Mipmap levels","4×","mipmapLevels","4",MIP);
        p.option("Texture filtering","None","textureFiltering","0",MODE);
        p.option("Anisotropic filtering","2×","maxAnisotropyBit","1",SettingsRules.number(0,8,true));
        p.mod("Texel interpolation","Nearest","sodium-options.json","/quality/pixel_filtering_mode","\"NEAREST\"",TOKEN);
        p.mod("Fluid culling","Optimized","sodium-options.json","/quality/hidden_fluid_culling","true",BOOL);
        p.mod("Fluid shaping","Vanilla","sodium-options.json","/quality/improved_fluid_shaping","false",BOOL);

        p.group("Video · Performance");
        p.mod("Chunk update threads","Default","sodium-options.json","/performance/chunk_builder_threads","0",SettingsRules.number(0,1024,true));
        p.mod("Chunk updates","Deferred","sodium-options.json","/performance/chunk_build_defer_mode","\"ALWAYS\"",TOKEN);
        p.mod("Use block face culling","On","sodium-options.json","/performance/use_block_face_culling","true",BOOL);
        p.mod("Use fog occlusion","On","sodium-options.json","/performance/use_fog_occlusion","true",BOOL);
        p.mod("Use spherical render fog","Off","sodium-options.json","/performance/use_spherical_render_fog","false",BOOL);
        p.mod("Use entity culling","On","sodium-options.json","/performance/use_entity_culling","true",BOOL);
        p.mod("Animate only visible textures","On","sodium-options.json","/performance/animate_only_visible_textures","true",BOOL);
        p.mod("Use no error context","On","sodium-options.json","/performance/use_no_error_g_l_context","true",BOOL);
        p.option("Reduce FPS when","Minimized","inactivityFpsLimit","\"minimized\"",TOKEN);
        p.mod("Block transparency limits","Safe","sodium-options.json","/performance/quad_splitting_mode","\"SAFE\"",TOKEN);

        p.group("Video · Mods");
        p.mod("Custom animations","On","animatica.properties","animated_textures","true",BOOL);
        p.mod("Play-once restart","When Shown","animatica.properties","play_once_restart","when_drawn",allowed("when_drawn","on_reload"));
        p.mod("Cull Fewer Leaves","On","cull-fewer-leaves.toml","enabled","true",BOOL);
        p.mod("Depth","2","cull-fewer-leaves.toml","depth","2",SettingsRules.number(0,100,true));
        p.mod("Random rejection","0%","cull-fewer-leaves.toml","randomRejection","0",SettingsRules.number(0,100,true));
        p.mod("Fast mangrove roots culling","Off","cull-fewer-leaves.toml","fastMangroveRootsCulling","false",BOOL);

        p.group("Sound");
        p.option("Master","100%","soundCategory_master","1.0",UNIT);
        p.option("Music","60%","soundCategory_music","0.6",UNIT);
        p.option("Jukebox / note blocks","70%","soundCategory_record","0.7",UNIT);
        p.option("Weather","15%","soundCategory_weather","0.15",UNIT);
        p.option("Blocks","100%","soundCategory_block","1.0",UNIT);
        p.option("Hostile mobs","60%","soundCategory_hostile","0.6",UNIT);
        p.option("Friendly mobs","100%","soundCategory_neutral","1.0",UNIT);
        p.option("Players","100%","soundCategory_player","1.0",UNIT);
        p.option("Ambient / environment","10%","soundCategory_ambient","0.1",UNIT);
        p.option("Narrator and voices volume","Off","soundCategory_voice","0.0",UNIT);
        p.option("UI","100%","soundCategory_ui","1.0",UNIT);
        p.option("Output device","System default","soundDevice","\"\"",DEVICE);
        p.option("Directional audio","Off","directionalAudio","false",BOOL);
        p.option("Sound subtitles","On","showSubtitles","true",BOOL);
        p.option("Music frequency","Frequent","musicFrequency","\"FREQUENT\"",TOKEN);
        p.option("Now playing toast","Pause Menu and Toast","musicToast","\"pause_and_toast\"",TOKEN);

        p.group("Controls");
        p.option("Sneak","Hold","toggleCrouch","false",BOOL);
        p.option("Sprint","Toggle","toggleSprint","true",BOOL);
        p.option("Attack / destroy","Hold","toggleAttack","false",BOOL);
        p.option("Use item / place block","Hold","toggleUse","false",BOOL);
        p.option("Auto-jump","Off","autoJump","false",BOOL);
        p.option("Sprint window","7","sprintWindow","7",SPRINT);
        p.option("Quit shortcuts","On","quitShortcuts","true",BOOL);
        p.option("Right-click emulation","Off","ctrlClickEmulatesRightClick","false",BOOL);
        p.option("Operator items tab","On","operatorItemsTab","true",BOOL);
        p.option("Load saved toolbar","X","key_key.loadToolbarActivator","key.keyboard.x",SettingsRules::binding);
        p.option("Save toolbar","Not bound","key_key.saveToolbarActivator","key.keyboard.unknown",SettingsRules::binding);
        p.option("Clear WorldEdit selection","Not bound","key_key.worldeditcui.clear","key.keyboard.unknown",SettingsRules::binding);
        p.show("Clashing / not bound","0 / 87","Counts only");

        p.group("Accessibility");
        p.show("Minecraft narrator","Not available","Unavailable in image");
        p.option("Narrator toggle shortcut","Off","narratorHotkey","false",BOOL);
        p.option("High contrast","Off","highContrast","false",BOOL);
        p.option("High contrast block outlines","On","highContrastBlockOutline","true",BOOL);
        p.option("Text background","On","backgroundForChatOnly","true",BOOL);
        p.option("Text background opacity","27%","textBackgroundOpacity","0.27",UNIT);
        p.option("Minecraft toast duration","1.0×","notificationDisplayTime","1.0",TOAST);
        p.option("Distortion effects","100%","screenEffectScale","1.0",UNIT);
        p.option("FOV effects","100%","fovEffectScale","1.0",UNIT);
        p.option("Darkness pulsing","100%","darknessEffectScale","1.0",UNIT);
        p.option("Damage Tilt","20%","damageTiltStrength","0.2",UNIT);
        p.option("Enchantment glint speed","50%","glintSpeed","0.5",UNIT);
        p.option("Enchantment glint strength","75%","glintStrength","0.75",UNIT);
        p.option("Hide sky flashes","Off","hideLightningFlashes","false",BOOL);
        p.option("Rotate with minecarts","Off","rotateWithMinecart","false",BOOL);
        p.option("Menu background blur","1","menuBackgroundBlurriness","1",BLUR);
        p.option("Black Mojang loading screen","Off","darkMojangStudiosBackground","false",BOOL);
        p.option("Title screen panorama speed","100%","panoramaScrollSpeed","1.0",UNIT);
        p.option("Hide title screen splash text","Off","hideSplashTexts","false",BOOL);

        p.group("Chat");
        p.option("Chat visibility","Shown","chatVisibility","0",MODE);
        p.option("Chat colors","On","chatColors","true",BOOL);
        p.option("Clickable web links","On","chatLinks","true",BOOL);
        p.option("Ask before opening links","On","chatLinksPrompt","true",BOOL);
        p.option("Chat message delay","None","chatDelay","0.0",DELAY);
        p.option("Hide matched names","On","hideMatchedNames","true",BOOL);
        p.option("Only show secure chat","Off","onlyShowSecureChat","false",BOOL);
        p.option("Chat text opacity","64%","chatOpacity","0.6",UNIT);
        p.option("Chat text size","52%","chatScale","0.52",UNIT);
        p.option("Chat line spacing","0%","chatLineSpacing","0.0",UNIT);
        p.option("Chat width","128 px","chatWidth","0.315",UNIT);
        p.option("Chat height when open","180 px","chatHeightFocused","1.0",UNIT);
        p.option("Chat height when closed","28 px","chatHeightUnfocused","0.05",UNIT);
        p.option("Command suggestions","On","autoSuggestions","true",BOOL);
        p.option("Reduced debug info","Off","reducedDebugInfo","false",BOOL);
        p.option("Keep unsent chat messages","Off","saveChatDrafts","false",BOOL);

        p.group("Online");
        p.show("Minecraft friends list","On","Account preference");
        p.show("Allow Minecraft friend requests","On","Account preference");
        p.option("Minecraft friend alerts in game","Off","inGameNotification","false",BOOL);
        p.option("Activity shown to Minecraft friends","Full","sharePresence","\"all\"",TOKEN);
        p.option("Show my name in server player lists","On","allowServerListing","true",BOOL);
        p.option("Realms news and invites","On","realmsNotifications","true",BOOL);

        p.group("OneClient · General");
        p.mod("Accept duo emote","None","polyplus.json","/acceptDuoEmoteKeybind","[]",PresetFiles::bindingArray);
        p.mod("Decline duo emote","None","polyplus.json","/declineDuoEmoteKeybind","[]",PresetFiles::bindingArray);
        p.mod("Ping","None","polyplus.json","/pingKeybind","[]",PresetFiles::bindingArray);
        p.mod("Detail distance","40 blocks","polyplus-cosmetics.json","/cosmeticDetailDistance","40.0",SettingsRules.number(0,4096,false));
        p.mod("Full detail players","16","polyplus-cosmetics.json","/cosmeticFullDetailPlayers","16.0",SettingsRules.number(0,4096,false));
        p.mod("Hide head cosmetics with helmet","On","polyplus-cosmetics.json","/hideHeadCosmeticsWithHelmet","true",BOOL);
        p.mod("Lobby time","Match theme","polyplus-lobby.json","/lobbyTime","\"THEME\"",TOKEN);
        p.mod("Clock format","12-hour","polyplus-lobby.json","/clockFormat","\"TWELVE_HOUR\"",TOKEN);
        p.mod("Scene capture","Often","polyplus-lobby.json","/lobbyCaptureFrequency","\"OFTEN\"",TOKEN);
        p.mod("Use OneClient settings pages","On","polyplus-screens.json","/customSettings","true",BOOL);

        p.group("OneClient · Main menu");
        p.mod("Hide Quickplay","Off","polyplus-mainmenu.json","/hideMainMenuQuickplay","false",BOOL);
        p.mod("Swap Quickplay and player preview","Off","polyplus-mainmenu.json","/swapMainMenuSideColumns","false",BOOL);
        p.mod("Hide alt manager","On","polyplus-mainmenu.json","/hideMainMenuAltManager","true",BOOL);
        p.mod("Hide social button","Off","polyplus-mainmenu.json","/hideMainMenuSocial","false",BOOL);
        p.mod("Hide wardrobe button","On","polyplus-mainmenu.json","/hideMainMenuCosmetics","true",BOOL);
        p.mod("Hide Realms button","On","polyplus-mainmenu.json","/hideMainMenuRealms","true",BOOL);
        p.mod("Hide host world button","Off","polyplus-mainmenu.json","/hideMainMenuHostWorld","false",BOOL);
        p.mod("Hide mod buttons","Off","polyplus-mainmenu.json","/hideMainMenuModButtons","false",BOOL);
        p.mod("Hide footer","Off","polyplus-mainmenu.json","/hideMainMenuFooter","false",BOOL);

        p.group("Better Block Entities");
        p.show("Enable BBE","On","Excluded mod");
        p.show("Shade mode","Vanilla","Excluded mod");
        p.show("Update scheduler","Fast","Excluded mod");
        p.show("Optimize signs","On","Excluded mod");
        p.show("Sign text","On","Excluded mod");
        p.show("Sign text render distance","20 blocks","Excluded mod");
        p.show("Sign text culling","On","Excluded mod");
        p.show("Optimize chests, banners and shulker boxes","All on","Excluded mod");
        p.show("Optimize decorated pots, bells and copper golem statues","All on","Excluded mod");
        p.show("Optimize shelves, campfires and lecterns","All on","Excluded mod");
        p.show("Animate chests, shulker boxes, decorated pots and bells","All on","Excluded mod");
        return List.copyOf(p.items);
    }
}
