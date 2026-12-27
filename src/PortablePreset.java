import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Personal assets are bundled at build time. Never import the build machine's
// options.txt, launcher account, server history, or absolute paths.
final class PortablePreset {
    private static final String BAR="/presets/1.21.11/hotbar.nbt";
    static boolean hasBar(String game){
        return "1.21.11".equals(game)&&PortablePreset.class.getResource(BAR)!=null;
    }
    static byte[] bar(String game)throws IOException{
        if(!hasBar(game))throw new IOException("No bundled hotbar for "+game);
        try(var in=PortablePreset.class.getResourceAsStream(BAR)){
            if(in==null)throw new IOException("Missing bundled hotbar");
            byte[] data=in.readNBytes(64000001);
            if(data.length>64000000)throw new IOException("Oversized bundled hotbar");
            Hotbar.verify(data,game);
            return data;
        }
    }
    // Seed only a new dedicated game folder. Existing files go through
    // PresetReview so unknown, protected and platform-specific fields survive.
    static byte[] options(String game)throws IOException{
        int version=PresetVersions.id(game);
        if(version<0)throw new IOException("Unsupported options version");
        var text=new StringBuilder("version:").append(version).append('\n');
        for(var item:PersonalPreset.ITEMS){
            String key=item.key(),value=item.value();
            if(!SettingsRules.OPTIONS.equals(item.file())||!item.available(game)||value.isEmpty()
                ||key.equals("key_key.worldeditcui.clear")||key.equals("preferredGraphicsBackend")
                ||key.equals("soundDevice")||key.equals("macFullscreenMenuVisibility")
                ||key.equals("ctrlClickEmulatesRightClick")||key.equals("quitShortcuts"))continue;
            if(!item.valid().test(value)||value.contains("\n")||value.contains("\r"))
                throw new IOException("Invalid preset field "+key);
            if(version<3218&&key.equals("ao"))value="2";
            if(version<2860&&key.equals("renderClouds"))value="true";
            text.append(key).append(':').append(value).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }
}
