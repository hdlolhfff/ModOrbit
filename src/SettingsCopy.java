import java.io.*;
import java.util.*;

// The broad comparison has no commit API. Only FpsTransfer builds reviewed edits.
final class SettingsCopy {
    private SettingsCopy(){}
    interface SharedConsent {
        boolean confirm(Target cluster,java.nio.file.Path directory)throws IOException;
    }
    interface Snapshot {
        String identity();
        SettingsRules.Profile profile();
        Set<String> protectedFiles();
        List<String> exclusions();
        void verify() throws IOException;
    }
    interface Guard { void check() throws IOException; }
    static void uninterrupted() throws IOException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Review interrupted");
    }
    static FpsTransfer review(Target source,List<Target> destinations,SharedConsent consent)throws IOException{
        PinnedDirectory.supported();
        validateSelection(source,destinations);
        SettingsInventory.requireGameClosed();
        var all=new ArrayList<SettingsInventory>();
        var roots=new HashSet<PinnedDirectory.Id>();
        for(Target t:selection(source,destinations)){
            uninterrupted();
            var state=new SettingsInventory(t,consent);
            if(!roots.add(state.directories.get(state.game))||
                    !state.game.equals(t.root())&&!roots.add(state.directories.get(t.root())))
                throw new IOException("Repeated physical directory");
            var config=state.directories.get(state.game.resolve("config"));
            if(config!=null&&!roots.add(config))throw new IOException("Repeated physical config directory");
            all.add(state);
        }
        return FpsTransfer.preview(all,compare(all,SettingsInventory::requireGameClosed));
    }
    private static List<Target> selection(Target source,List<Target> destinations){
        var result=new ArrayList<Target>();
        result.add(source);result.addAll(destinations);
        return result;
    }
    static boolean destination(Target t){
        return t.root().equals(t.hotbarRoot())&&Set.of("1.21.11","1.20.1").contains(t.game());
    }
    static void validateSelection(Target source,List<Target> destinations)throws IOException{
        if(source==null||!"26.4.1".equals(source.game())||destinations.isEmpty())throw new IOException("Choose a source and destinations");
        var ids=new HashSet<String>();
        var roots=new HashSet<java.nio.file.Path>();
        for(Target t:selection(source,destinations)){
            SettingsIdentity.eligible(t);
            if(t!=source&&!destination(t)||!source.oneClientData().equals(t.oneClientData())||
               !ids.add(t.clusterId())||!roots.add(t.root()))
                throw new IOException("Select distinct clusters in one OneClient data directory");
        }
    }
    static String compare(List<? extends Snapshot> all,Guard guard)throws IOException{
        if(all.size()<2)throw new IOException("Missing destination");
        var report=new StringBuilder("READ ONLY COMPARISON. These rows do not authorize any settings changes.\n")
            .append("Sequential observations only. Process exclusion is unproven. Differences are hypothetical. Mod activation and account ownership cannot be proven.\n")
            .append("Only known documents are parsed. Unopened entries may contain additional preferences.\n")
            .append("Worlds, profiles, account data and unrelated files are outside this review.\n");
        var from=all.getFirst();
        for(var state:all){
            uninterrupted();
            report.append(state==from?"\nSOURCE  ":"\nDESTINATION  ").append(state.identity()).append('\n');
            for(String line:state.exclusions())report.append(line).append('\n');
            if(state==from)continue;
            var owned=new TreeSet<>(from.protectedFiles());
            owned.addAll(state.protectedFiles());
            var plan=new SettingsRules(from.profile(),state.profile(),owned).plan();
            for(String row:plan.rows())report.append(row).append('\n');
        }
        // Two ordered sweeps narrow drift windows. They cannot establish atomic consent.
        guard.check();
        for(var state:all){uninterrupted();state.verify();}
        guard.check();
        for(int i=all.size()-1;i>=0;i--){uninterrupted();all.get(i).verify();}
        guard.check();
        uninterrupted();
        return report.toString();
    }
}
