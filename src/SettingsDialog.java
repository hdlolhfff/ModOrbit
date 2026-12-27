import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

final class SettingsDialog {
    private static boolean confirmShared(ModOrbit app,Target cluster,java.nio.file.Path directory)throws java.io.IOException{
        boolean[] agreed={false};
        try{
            SwingUtilities.invokeAndWait(()->{
                var text=new JTextArea(SettingsIdentity.label(cluster)+"\n\nShared settings directory\n"+
                    SettingsIdentity.display(directory.toString())+
                    "\n\nOther clusters may have changed these files. The last writer is unknown.",7,72);
                text.setEditable(false);
                text.setLineWrap(true);
                Object[] choices={"Compare this shared directory","Cancel"};
                agreed[0]=JOptionPane.showOptionDialog(app,new JScrollPane(text),"Confirm shared source",
                    JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,choices,choices[1])==0;
            });
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new java.io.InterruptedIOException();
        }catch(java.lang.reflect.InvocationTargetException e){
            throw new java.io.IOException("Cannot confirm shared source",e);
        }
        return agreed[0];
    }
    static void show(ModOrbit app){
        var source=new JComboBox<String>();
        var sources=new ArrayList<Target>();
        var checks=new ArrayList<JCheckBox>();
        var destinations=new ArrayList<Target>();
        var roots=new java.util.TreeSet<String>();
        var omissions=new ArrayList<String>();
        var list=new JPanel();
        list.setLayout(new BoxLayout(list,BoxLayout.Y_AXIS));
        for(int i=0;i<app.targets.getItemCount();i++){
            Target t=app.targets.getItemAt(i);
            if(t==null||t.oneClientData()==null)continue;
            roots.add(SettingsIdentity.display(t.oneClientData().toString()));
            if(!List.of("26.4.1","1.21.11","1.20.1").contains(t.game()))continue;
            String label=SettingsIdentity.display(t.name())+" ("+t.game()+")";
            try{SettingsIdentity.eligible(t);}catch(java.io.IOException unavailable){
                String why=!t.issue().isBlank()?t.issue():!t.installIssue().isBlank()?t.installIssue():unavailable.getMessage();
                omissions.add(label+" — "+SettingsIdentity.display(why));
                continue;
            }
            if(t.game().equals("26.4.1")){
                sources.add(t);
                source.addItem(SettingsIdentity.label(t));
            }
            if(SettingsCopy.destination(t)){
                var box=new JCheckBox(SettingsIdentity.label(t));
                box.setEnabled(false);
                box.setToolTipText(SettingsIdentity.display(t.root().toString()));
                checks.add(box);destinations.add(t);list.add(box);
            }else if(!t.game().equals("26.4.1"))omissions.add(label+" — shared settings. Choose a dedicated destination.");
        }
        if(sources.stream().noneMatch(s->destinations.stream().anyMatch(t->
                !s.equals(t)&&s.oneClientData().equals(t.oneClientData())))){
            var lines=new ArrayList<String>();
            lines.add("For your screenshot settings across all supported releases, use Apply preset… in the main window.");
            if(roots.isEmpty())lines.add("No OneClient instances loaded. Refresh or browse to your OneClient data folder.");
            else{
                if(sources.isEmpty())lines.add("Missing a ready 26.4.1 Fabric source.");
                if(destinations.isEmpty())lines.add("Missing a dedicated 1.21.11 or 1.20.1 Fabric destination.");
                if(!sources.isEmpty()&&!destinations.isEmpty())lines.add("Choose instances from the same OneClient data folder.");
                lines.addAll(roots);
                lines.addAll(omissions);
            }
            var description=new JTextArea(String.join("\n",lines),Math.min(10,lines.size()+2),68);
            description.setEditable(false);description.setLineWrap(true);description.setCaretPosition(0);
            JOptionPane.showMessageDialog(app,new JScrollPane(description),"Settings unavailable",JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        for(String reason:omissions){
            var skipped=new JLabel("Skipped   "+reason);
            skipped.setToolTipText(reason);
            list.add(skipped);
        }
        source.setSelectedIndex(-1);
        source.addActionListener(e->{
            for(int i=0;i<checks.size();i++){
                int index=source.getSelectedIndex();
                Target t=destinations.get(i);
                boolean eligible=index>=0&&!t.equals(sources.get(index))&&
                    t.oneClientData().equals(sources.get(index).oneClientData());
                if(!eligible)checks.get(i).setSelected(false);
                checks.get(i).setEnabled(eligible);
            }
        });
        var scroll=new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(670,155));
        var closed=new JCheckBox("Minecraft is closed. OneClient can stay open.");
        Object[] buttons={"Preview changes","Cancel"};
        Object[] message={"Choose 26.4.1 Fabric. Shared sources are comparison only. Only two Sodium Extra FPS flags can transfer.",source,
            "Dedicated destinations",scroll,closed};
        while(JOptionPane.showOptionDialog(app,message,"Settings comparison and FPS transfer",JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE,null,buttons,buttons[1])==0){
            var from=source.getSelectedIndex()<0?null:sources.get(source.getSelectedIndex());
            var to=new ArrayList<Target>();
            for(int i=0;i<checks.size();i++)if(checks.get(i).isSelected())to.add(destinations.get(i));
            if(from==null||to.isEmpty()||!closed.isSelected()){
                JOptionPane.showMessageDialog(app,"Choose a source and destinations and confirm Minecraft is closed.");
                continue;
            }
            app.discard();
            app.runTask(()->{
                var review=SettingsCopy.review(from,List.copyOf(to),(t,path)->confirmShared(app,t,path));
                boolean[] apply={false};
                SwingUtilities.invokeAndWait(()->{
                    var text=new JTextArea(review.summary(),28,86);
                    text.setLineWrap(true);text.setWrapStyleWord(true);
                    text.setEditable(false);text.setCaretPosition(0);
                    if(review.count()==0){
                        JOptionPane.showMessageDialog(app,new JScrollPane(text),
                            "Comparison only • no eligible changes",JOptionPane.INFORMATION_MESSAGE);
                        return;
                    }
                    var confirm=new JCheckBox("I reviewed each APPLY row. Minecraft and other settings editors are closed.");
                    Object[] actions={"Back up and copy FPS settings","Cancel"};
                    Object[] details={new JScrollPane(text),
                        "Keep OneClient idle. Each destination gets a private backup. An interruption can leave partial changes.",confirm};
                    int result=JOptionPane.showOptionDialog(app,details,"Review "+review.count()+" settings file(s)",
                        JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,actions,actions[1]);
                    apply[0]=result==0&&confirm.isSelected();
                });
                if(!apply[0]){app.log("Settings preview closed. Nothing applied.");return;}
                var result=review.apply();
                for(int i=0;i<result.changed().size();i++)
                    app.log("Updated FPS preferences  "+result.changed().get(i)+"\nVerified backup  "+result.backups().get(i));
            });
            return;
        }
    }
}
