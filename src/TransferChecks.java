import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class TransferChecks {
    static final String DOC="config/continuity.json"; // Existing allowlisted location, entirely fictional fields.
    static final String BEFORE="version:fixture-b\nfixture_value:1\nunknown:keep:it\n";
    static final String AFTER=BEFORE.replace("value:1","value:2");
    static final String CONFIG="{ \"fixture_flag\" : false, \"unknown\" : [1.00, null] }\r\n";
    static final String OTHER="other";
    static final List<SettingsTransfer.Mapping> POLICY=List.of(
        new SettingsTransfer.Mapping("fixture-a","fixture-b","options.txt","fixture_value",Set.of("1","2")),
        new SettingsTransfer.Mapping("fixture-a","fixture-b",DOC,"/fixture_flag",Set.of("true","false")),
        new SettingsTransfer.Mapping("fixture-a","fixture-b","options.txt","fixture_absent",Set.of("1","2")));
    final Path root,source,first,second;
    static void check(boolean ok,String label){SettingsWriteChecks.check(ok,label);}
    TransferChecks(Path base,String name)throws IOException{
        root=Files.createDirectory(base.resolve(name));
        source=seed("source","version:fixture-a\nfixture_value:2\nunknown:private\n","{\"fixture_flag\":true}");
        first=seed("first",BEFORE,CONFIG);
        second=seed("second",BEFORE,CONFIG);
    }
    Path seed(String name,String options,String config)throws IOException{
        Path p=Files.createDirectory(root.resolve(name));
        Files.createDirectory(p.resolve("config"));
        Files.writeString(live(p),options,StandardOpenOption.CREATE_NEW);
        Files.writeString(p.resolve(DOC),config,StandardOpenOption.CREATE_NEW);
        return p;
    }
    static Path live(Path p){return p.resolve("options.txt");}
    static Path archive(Path path)throws IOException{
        try(var names=Files.list(path)){
            var list=names.filter(p->p.getFileName().toString().startsWith(SettingsWrite.PREFIX)).toList();
            check(list.size()==1,"one retained archive");
            return list.getFirst();
        }
    }
    static SettingsTransfer.Side side(Path p){return new SettingsTransfer.Side(p,false,Set.of());}
    SettingsTransfer plan()throws IOException{
        return SettingsTransfer.plan(side(source),List.of(side(first),side(second)),POLICY,()->{});
    }
    static void exact(Path p,String text)throws IOException{
        check(Arrays.equals(Files.readAllBytes(p),text.getBytes(UTF_8)),"unexpected bytes at "+p);
    }
    static void overwrite(Path p,boolean truncate)throws IOException{
        if(truncate)Files.writeString(p,OTHER,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING);
        else Files.writeString(p,OTHER,StandardOpenOption.WRITE);
    }
    static void success(Path base)throws Exception{
        var t=new TransferChecks(base,"normal");
        var noApproval=SettingsTransfer.preview(side(t.source),List.of(side(t.first)),()->{});
        check(noApproval.changedDocuments()==0&&noApproval.review().contains("OMITTED"),"no production approvals");
        SettingsWriteChecks.reject(()->noApproval.apply((p,i)->{}),"No unused eligible");
        var unapproved=new SettingsTransfer.Mapping("5141","4671","options.txt","fixture_value",Set.of("1","2"));
        SettingsWriteChecks.reject(()->SettingsTransfer.plan(side(t.source),List.of(side(t.first)),List.of(unapproved),()->{}),
            "explicitly synthetic");
        var protectedPlan=SettingsTransfer.plan(side(t.source),
            List.of(new SettingsTransfer.Side(t.first,false,Set.of(DOC))),POLICY,()->{});
        check(protectedPlan.changedDocuments()==1&&protectedPlan.review().contains("(managed)"),"managed omission");
        var plan=t.plan();
        check(plan.changedDocuments()==4&&plan.review().contains("OMITTED")&&!plan.review().contains("private"),"proposal");
        var result=plan.apply((phase,index)->{
            if(phase.equals("gap")&&index==0){
                exact(archive(t.second).resolve("original-2"),BEFORE);
                exact(archive(t.second).resolve("original-3"),CONFIG);
            }
        });
        check(result.changed().size()==4&&result.backups().size()==4,"four document results");
        for(Path d:List.of(t.first,t.second)){
            int i=d.equals(t.first)?0:2;
            exact(live(d),AFTER);
            exact(d.resolve(DOC),CONFIG.replace("false","true"));
            exact(archive(d).resolve("original-"+i),BEFORE);
            exact(archive(d).resolve("exchange-"+i),BEFORE);
            exact(archive(d).resolve("original-"+(i+1)),CONFIG);
            exact(archive(d).resolve("exchange-"+(i+1)),CONFIG);
            check(Files.exists(archive(d).resolve("COMPLETE")),"receipt");
        }
        SettingsWriteChecks.reject(()->plan.apply((p,i)->{}),"No unused eligible");
        System.out.println("PASS synthetic transfer, zero public approvals, omissions, nested JSON, all backups before swap");
    }
    static void drift(Path base,boolean truncate,boolean after)throws Exception{
        var t=new TransferChecks(base,"drift-"+truncate+"-"+after);
        var plan=t.plan();
        boolean[] reached={false};
        SettingsWriteChecks.reject(()->plan.apply((phase,i)->{
            if(i==0&&phase.equals(after?"swapped":"intent")){
                reached[0]=true;
                overwrite(live(t.second),truncate);
            }
        }),"Snapshot drift");
        check(reached[0],"injection reached");
        exact(live(t.first),after?AFTER:BEFORE);
        exact(live(t.second),truncate?OTHER:OTHER+BEFORE.substring(OTHER.length()));
        exact(t.first.resolve(DOC),CONFIG);exact(t.second.resolve(DOC),CONFIG);
        exact(archive(t.first).resolve("original-0"),BEFORE);
        exact(archive(t.first).resolve("exchange-0"),after?BEFORE:AFTER);
        exact(archive(t.second).resolve("original-2"),BEFORE);
        check(!Files.exists(archive(t.first).resolve("COMPLETE")),"no success marker");
        // A fresh operation on the intact first target alone must see the unresolved batch.
        var editor=GameOptions.open(live(t.first));
        var reverse=editor.merge(after?BEFORE:AFTER,false);
        SettingsWriteChecks.reject(()->editor.save(reverse,()->{}),"Unresolved archive");
        System.out.println("PASS target 2 drift truncate="+truncate+" afterSwap="+after+" live2Bytes="+Files.size(live(t.second)));
    }
    static void interrupted(Path base,String cut)throws Exception{
        var t=new TransferChecks(base,"cut-"+cut);
        SettingsWriteChecks.reject(()->t.plan().apply((phase,i)->{
            if(phase.equals(cut))throw new InterruptedIOException("injected "+cut);
        }),"injected "+cut);
        exact(archive(t.first).resolve("original-0"),BEFORE);
        boolean swapped=Set.of("swapped","verified","before-complete").contains(cut);
        exact(live(t.first),swapped?AFTER:BEFORE);
        exact(live(t.second),cut.equals("before-complete")?AFTER:BEFORE);
        check(!Files.exists(archive(t.first).resolve("COMPLETE")),"no completion");
        if(!cut.equals("backup"))exact(archive(t.first).resolve("exchange-0"),swapped?BEFORE:AFTER);
        System.out.println("PASS stopped at "+cut);
    }
    static void race(Path base,boolean candidate)throws Exception{
        var t=new TransferChecks(base,"race-"+candidate);
        SettingsWriteChecks.reject(()->t.plan().apply((phase,i)->{
            if(i!=0||!phase.equals("gap"))return;
            var p=candidate?archive(t.first).resolve("exchange-0"):live(t.first);
            Files.move(p,t.root.resolve("prior"));
            Files.writeString(p,OTHER,StandardOpenOption.CREATE_NEW);
        }),"Concurrent replacement");
        exact(archive(t.first).resolve("original-0"),BEFORE);
        exact(archive(t.first).resolve("exchange-0"),candidate?BEFORE:OTHER);
        exact(live(t.first),candidate?OTHER:AFTER);
        exact(t.root.resolve("prior"),candidate?AFTER:BEFORE);
        exact(live(t.second),BEFORE);
        System.out.println("PASS last-gap race candidate="+candidate+" retained competing entry");
    }
    static void run(Path base)throws Exception{
        success(base);
        for(boolean truncate:List.of(false,true))for(boolean after:List.of(false,true))drift(base,truncate,after);
        for(String cut:List.of("backup","intent","swapped","verified","before-complete"))interrupted(base,cut);
        race(base,false);race(base,true);
        var t=new TransferChecks(base,"source-drift");
        var plan=t.plan();
        overwrite(live(t.source),true);
        SettingsWriteChecks.reject(()->plan.apply((p,i)->{}),"Snapshot drift");
        exact(live(t.first),BEFORE);
        var locked=new TransferChecks(base,"locked");
        try(var d=new PinnedDirectory(locked.first)){
            d.lockSettings();
            SettingsWriteChecks.reject(()->locked.plan().apply((p,i)->{}),"exclusive settings directory lock");
        }
        exact(live(locked.first),BEFORE);
        System.out.println("PASS source drift and competing lease");
    }
}
