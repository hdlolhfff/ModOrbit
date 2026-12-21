import java.nio.file.*;
import java.util.*;
import javax.swing.*;
class GuiTest {
    static ModOrbit app;
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("orbit-gui-");
        try{
            for(String f:List.of("instance.cfg","mmc-pack.json"))Files.copy(Path.of("fixtures/gui-1.20",f),root.resolve(f));
            Files.createDirectories(root.resolve("minecraft/mods"));
            Target t=Target.open(root);
            SwingUtilities.invokeAndWait(()->{
                try{
                    app=new ModOrbit();
                    app.targets.addItem(t);app.targets.setSelectedItem(t);
                    app.groups.getLast().doClick();app.setVisible(true);app.preview.doClick();
                }catch(Exception e){throw new RuntimeException(e);}
            });
            long deadline=System.nanoTime()+600000000000L;
            boolean[] busy={true};
            while(busy[0]&&System.nanoTime()<deadline){
                Thread.sleep(500);
                SwingUtilities.invokeAndWait(()->busy[0]=app.busy);
            }
            SwingUtilities.invokeAndWait(()->{
                if(app.plan==null||!app.install.isEnabled()||!app.plan.files.containsKey("baritone")||
                   app.output.getText().lines().filter(l->l.contains("SOURCE DISABLED")).count()!=5)
                    throw new AssertionError(app.output.getText());
                System.out.println("GUI All / Fabric 1.20 passed, ready "+app.plan.files.size()+" skipped "+app.plan.failed.size());
            });
            try(var paths=Files.list(root.resolve("minecraft/mods"))){if(paths.findAny().isPresent())throw new AssertionError("Preview wrote mods");}
        }finally{
            SwingUtilities.invokeAndWait(()->{if(app!=null){app.discard();app.dispose();}});
            try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
}
