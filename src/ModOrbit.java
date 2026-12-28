import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.io.*;

public class ModOrbit extends JFrame {
    final Dashboard dashboard;
    static final String SELECT_INSTANCE="Select instance…";
    String targetPrompt=SELECT_INSTANCE;
    Path browsedData;
    JComboBox<Target> targets=new JComboBox<>();
    JTextField game=new JTextField(7),build=new JTextField(7),runtime=new JTextField(7);
    List<JToggleButton> groups=new ArrayList<>();
    JTextArea output=new JTextArea(17,70);
    JButton browse=new JButton("Browse…"),preview=new JButton("Preview & verify"),install=new JButton("Install"),refresh=new JButton("Refresh");
    JButton checkUpdates=new JButton("Check for updates");
    JMenuItem options=new JMenuItem("Minecraft options…"),bars=new JMenuItem("Import hotbar…");
    JMenuItem reviewManaged=new JMenuItem("Review OneClient-managed mods");
    JLabel status=new JLabel(SELECT_INSTANCE);
    JTextField destination=new JTextField(65);
    final PreviewClient verifier=new PreviewClient(this::log);
    PreviewEngine.Summary plan;
    boolean busy;
    private final JButton cancelPreview=new JButton("Cancel preview");
    private Thread previewThread;
    private volatile boolean cancelled;
    private final StringBuilder pendingLog=new StringBuilder();
    private boolean flushPending;
    private final javax.swing.Timer logTimer=new javax.swing.Timer(100,e->flushLog());
    record Selection(Target target,String game,String loader,String build,String runtime,List<String> categories){
        String previewIssue(){
            if(target==null)return SELECT_INSTANCE;
            if(!target.issue().isBlank())return target.issue();
            if(!Target.supportedLoader(loader))return "Use Imports for this loader.";
            if(target.nonFabric()&&!target.installIssue().isBlank())return target.installIssue();
            if(categories.isEmpty())return "Select FPS, PvP, QoL or All to preview mods.";
            if(!Target.isSupportedGame(game))return "Choose a supported Minecraft release.";
            if(!Target.buildMatches(loader,build))return "Check the "+target.loaderLabel()+" build, then refresh.";
            if(!runtime.matches("[0-9]+([.][0-9]+)*([+-].*)?"))
                return target.javaVersion().isBlank()?"Enter the version in Game Java.":"Check Game Java in OneClient, then refresh.";
            return "";
        }
    }
    Selection approved;
    ModOrbit()throws Exception{
        super("ModOrbit "+Diagnostics.VERSION);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        getGlassPane().addMouseListener(new MouseAdapter(){});
        addWindowListener(new WindowAdapter(){public void windowClosing(WindowEvent e){if(!busy){verifier.close();dispose();}}});
        dashboard=new Dashboard(this,cancelPreview);
        logTimer.setRepeats(false);
        cancelPreview.setVisible(false);
        cancelPreview.addActionListener(e->{
            if(previewThread==null||cancelled)return;
            cancelled=true;
            cancelPreview.setEnabled(false);
            status.setText("Cancelling preview…");
            previewThread.interrupt();
        });
        var edits=new DocumentListener(){
            public void insertUpdate(DocumentEvent e){inputsChanged();}
            public void removeUpdate(DocumentEvent e){inputsChanged();}
            public void changedUpdate(DocumentEvent e){inputsChanged();}
        };
        for(var field:List.of(game,build,runtime))field.getDocument().addDocumentListener(edits);
        targets.addActionListener(e->select());
        refresh.addActionListener(e->refreshTargets());
        browse.addActionListener(e->{
            JFileChooser fc=new JFileChooser();
            fc.setDialogTitle("Choose OneClient, a modpack, or its Minecraft game folder");
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            try{
                Path data=browsedData!=null?browsedData:OneClient.defaultData();
                if(data!=null && Files.isDirectory(data.resolve(OneClient.CLUSTERS)))
                    fc.setCurrentDirectory(data.resolve(OneClient.CLUSTERS).toFile());
            }catch(IOException ignored){}
            if(fc.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)try{
                Path chosen=fc.getSelectedFile().toPath().toAbsolutePath().normalize();
                var found=Target.browse(chosen);
                if(found.isEmpty())throw new IOException("No registered instances in this folder.");
                var first=found.getFirst();
                if(first.oneClientData()==null){
                    if(first.game().isBlank()||first.loader().isBlank())
                        throw new IOException("Choose a pack root or its game folder containing options.txt.");
                    if(!first.issue().isBlank())throw new IOException(first.issue());
                    for(int i=targets.getItemCount()-1;i>=0;i--)
                        if(targets.getItemAt(i).root().equals(first.root()))targets.removeItemAt(i);
                    targets.addItem(first);targets.setSelectedItem(first);
                }else{
                    browsedData=first.oneClientData();
                    var all=chosen.equals(first.root())?OneClient.discover(browsedData):found;
                    showInstances(all,chosen.equals(first.root())?first:null);
                }
            }catch(Exception ex){error(ex);}
        });
        options.addActionListener(e->{
            try{
                Target target=(Target)targets.getSelectedItem();
                if(target!=null&&OneClient.config()!=null){
                    Object[] choices={"Selected instance","OneClient main","Cancel"};
                    int choice=JOptionPane.showOptionDialog(this,"Which settings do you want to edit?",
                        "Minecraft options",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,choices,choices[0]);
                    if(choice<0||choice==2)return;
                    if(choice==1)target=null;
                }
                OptionsEditor.show(this,target);
            }
            catch(Exception ex){error(ex);}
        });
        bars.addActionListener(e->hotbar());
        reviewManaged.addActionListener(e->{
            var target=(Target)targets.getSelectedItem();
            if(target==null)return;
            discard();
            output.setText("");
            runTask(()->log(UpdateOwnership.preview(target).review(target)));
        });
        checkUpdates.addActionListener(e->{try{previewUpdates(selection());}catch(Exception ex){error(ex);}});
        preview.addActionListener(e->{try{preview(selection());}catch(Exception ex){error(ex);}});
        install.addActionListener(e->{try{
            SettingsInventory.requireGameClosed();
            Selection selected=selection();
            if(!selected.equals(approved))throw new IOException("Selection changed. Preview again");
            if(!selected.target.installIssue().isBlank())throw new IOException(selected.target.installIssue());
            if(yes("Install "+plan.count()+" new JARs into "+selected.target.mods()+"?\n"+
                   plan.details()+"\nKeep Minecraft closed. Existing mods stay untouched.")){
                runTask(()->{
                    try{
                        verifier.install();
                    }finally{SwingUtilities.invokeLater(this::discard);}
                });
            }
        }catch(Exception ex){error(ex);}});
        setMinimumSize(new Dimension(940,666));
        setSize(1080,700);
        setLocationRelativeTo(null);
        refreshTargets();
    }
    void importPack(PackPreset.Mode mode){
        Target t=(Target)targets.getSelectedItem();
        if(t==null||busy)return;
        discard();output.setText("");
        runTask(()->{
            var transfer=new PackPreset(t,mode,null);
            log(transfer.summary);
            if(transfer.change!=null)log(transfer.change.summary());
            var confirm=new java.util.concurrent.FutureTask<Boolean>(() ->
                t.equals(targets.getSelectedItem())&&yes(transfer.summary+"\n\n"+mode.label+"?"));
            SwingUtilities.invokeAndWait(confirm);
            if(confirm.get())transfer.apply(this::log);
            else log("Import cancelled. No files changed.");
        });
    }
    void showInstances(List<Target> found,Target previous){
        discard();
        targetPrompt=found.isEmpty()?"No instances found":SELECT_INSTANCE;
        targets.removeAllItems();
        for(Target t:found)targets.addItem(t);
        targets.setSelectedIndex(targets.getItemCount()==1?0:-1);
        if(previous!=null)for(int i=0;i<targets.getItemCount();i++){
            Target t=targets.getItemAt(i);
            if(t.root().equals(previous.root())&&t.clusterId().equals(previous.clusterId())){
                targets.setSelectedIndex(i);break;
            }
        }
        select();
        targets.repaint();
        if(targets.getItemCount()==0)status.setText("Choose a modpack with Browse…");
    }
    void refreshTargets(){
        Target previous=(Target)targets.getSelectedItem();
        try{
            Path data=browsedData!=null?browsedData:OneClient.defaultData();
            var all=new ArrayList<Target>();
            if(data!=null&&OneClient.isData(data))all.addAll(OneClient.discover(data));
            all.addAll(Target.findPrism());
            if(previous!=null&&previous.oneClientData()==null&&all.stream().noneMatch(t->t.root().equals(previous.root())))
                all.add(Target.open(previous.root()));
            showInstances(all,previous);
            if(targets.getItemCount()>0&&output.getText().startsWith("OneClient discovery failed")){output.setText("");dashboard.inventory();}
        }catch(Exception ex){
            showInstances(List.of(),null);
            Diagnostics.failure("Discover OneClient",ex);
            dashboard.activity();
            String reason=Objects.toString(ex.getMessage(),"Discovery unavailable");
            targetPrompt="OneClient unavailable. Try Refresh.";
            status.setText("OneClient discovery: "+reason);
            output.setText("OneClient discovery failed\n\n"+reason+
                "\n\nWait for OneClient to finish syncing, then click Refresh. No instance has been selected.");
            output.setCaretPosition(0);
            targets.repaint();
        }
    }

    void select(){
        discard();
        Target t=(Target)targets.getSelectedItem();
        targets.setToolTipText(t==null?null:t.root().toString());
        game.setText(t==null?"":t.game());runtime.setText(t==null?"":t.javaVersion().isBlank()?Target.recommendedJava(t.game()):t.javaVersion());build.setText(t==null?"":t.build());
        build.setToolTipText(t==null?null:t.build());
        destination.setText(t==null||t.mods()==null?"":t.mods().toString());
        destination.setToolTipText(destination.getText());
        destination.setCaretPosition(destination.getText().length());
        game.setEditable(t!=null&&t.game().isBlank());
        build.setEditable(t!=null&&t.build().isBlank()&&t.oneClientData()==null);
        runtime.setEditable(t!=null&&(t.oneClientData()==null||t.javaVersion().isBlank()));
        dashboard.selected(t);
        updateTargetActions();
    }

    void inputsChanged(){
        if(busy||targets.getSelectedItem()==null)return;
        discard();
        updateTargetActions();
    }

    void updateTargetActions(){
        Selection inputs=currentInputs();
        Target t=inputs.target();
        dashboard.availability(t);
        boolean available=t!=null&&t.issue().isBlank();
        String issue=inputs.previewIssue();
        preview.setEnabled(issue.isEmpty());
        preview.setToolTipText(issue.isEmpty()?null:issue);
        bars.setEnabled(available&&!t.nonFabric()&&t.hotbarRoot()!=null&&(t.game().isBlank()||PresetVersions.id(t.game())>0));
        install.setEnabled(available&&issue.isEmpty()&&t.installIssue().isBlank()&&inputs.equals(approved)&&
            plan!=null&&(plan.count()>0||!t.nonFabric()&&PresetVersions.id(t.game())>0&&t.oneClientData()!=null));
        checkUpdates.setEnabled(available&&!t.nonFabric()&&t.oneClientData()!=null&&t.installIssue().isBlank());
        reviewManaged.setEnabled(t!=null&&t.oneClientData()!=null);
        preview.putClientProperty("primary",!install.isEnabled());
        install.putClientProperty("primary",true);
        preview.repaint();install.repaint();
        if(t==null)status.setText(targetPrompt);
        else if(available&&dashboard.importing()){
            if(PresetVersions.id(t.game())<0)status.setText("No preset available for Minecraft "+t.game()+".");
            else if(!t.canInstall())status.setText(t.installIssue().isBlank()?"Settings and hotbar imports only for this loader.":t.installIssue());
            else status.setText("Import your settings or choose Mods to preview "+t.loaderLabel()+" downloads.");
        }
        else if(!issue.isEmpty())status.setText(issue);
        else if(!t.installIssue().isBlank())status.setText(t.installIssue());
        else if(install.isEnabled())status.setText("Review the preview before installing.");
        else if(approved!=null)status.setText("No new mods to install. Review the preview.");
        else status.setText("Ready to preview.");
    }

    Selection currentInputs(){
        Target t=(Target)targets.getSelectedItem();
        return new Selection(t,game.getText().trim(),t==null?"fabric":t.loader(),
            build.getText().trim(),runtime.getText().trim(),
            groups.stream().filter(AbstractButton::isSelected).map(AbstractButton::getText).toList());
    }
    Selection selection()throws Exception{
        Selection s=currentInputs();
        if(s.target==null)throw new IOException("Choose a target");
        s.target.validateInstall();
        if(!Target.isSupportedGame(s.game))throw new IOException("Enter an exact release, 1.16 or later");
        return s;
    }
    void preview(Selection s)throws Exception{
        String issue=s.previewIssue();
        if(!issue.isEmpty())throw new IOException(issue);
        discard();output.setText(s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n");
        runPreview(()->{
            plan=verifier.prepare(s,false);
            approved=s;
        });
    }
    void previewUpdates(Selection s)throws IOException{
        if(s.target.nonFabric()||s.target.oneClientData()==null||!s.target.installIssue().isBlank())
            throw new IOException("Select an initialized OneClient Fabric cluster.");
        discard();
        output.setText("EXISTING MODS   /   "+s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n\n");
        runPreview(()->verifier.prepare(s,true));
    }

    void hotbar(){
        try{
            SettingsInventory.closed();
            Selection s=selection();
            Path root=s.target.hotbarRoot();
            if(root==null)throw new IOException("Choose a target with a dedicated game folder for hotbar import.");
            var fc=new JFileChooser();
            if(fc.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
            Path source=fc.getSelectedFile().toPath();
            if(yes("Import "+source+" into "+root+"?\nMatching data version only. Existing hotbars remain active with a backup and separate candidate."))
                runTask(()->log(Installer.hotbar(source,root,s.game,()->{
                    SettingsInventory.closed();
                    s.target.revalidate();
                    OneClientSnapshot.requireClosed();
                })));
        }catch(Exception ex){error(ex);}
    }
    void discard(){
        if(plan!=null)verifier.discard();
        plan=null;approved=null;
        install.setEnabled(false);
    }
    boolean yes(String text){return JOptionPane.showConfirmDialog(this,text,"ModOrbit",JOptionPane.YES_NO_OPTION)==0;}
    static String message(Exception ex){
        return ex instanceof IOException&&ex.getMessage()!=null&&!ex.getMessage().isBlank()?ex.getMessage():ex.toString();
    }
    void error(Exception ex){Diagnostics.failure("Action failed",ex);JOptionPane.showMessageDialog(this,message(ex),"ModOrbit",JOptionPane.ERROR_MESSAGE);}
    void log(String text){
        Diagnostics.info(text);
        synchronized(pendingLog){
            pendingLog.append(text).append('\n');
            if(flushPending)return;
            flushPending=true;
        }
        // Coalesce progress bursts before Swing lays out the wrapped text.
        SwingUtilities.invokeLater(()->{
            if(busy)logTimer.start();
            else flushLog();
        });
    }
    private void flushLog(){
        String batch;
        synchronized(pendingLog){
            batch=pendingLog.toString();
            pendingLog.setLength(0);flushPending=false;
        }
        if(batch.isEmpty())return;
        output.append(batch);
        output.setCaretPosition(output.getDocument().getLength());
    }
    interface Job{void execute()throws Exception;}
    void runTask(Job job){runTask(job,false);}
    private void runPreview(Job job){runTask(job,true);}
    private void runTask(Job job,boolean cancellable){
        if(busy)return;
        busy=true;cancelled=false;
        status.setText(cancellable?"Preparing preview…":"Working…   Keep ModOrbit open");
        var glass=(JComponent)getGlassPane();
        glass.setVisible(!cancellable);
        dashboard.busy(true);
        Diagnostics.info(cancellable?"Preview started":"Operation started");
        long started=System.nanoTime();
        var clock=new javax.swing.Timer(1000,e->{
            if(busy&&!cancelled){
                long seconds=(System.nanoTime()-started)/1_000_000_000L;
                String activity=!cancellable?"Working…   Keep ModOrbit open":verifier.compatibilityMode()?"Checking mods in compatibility mode…":"Checking mods…";
                status.setText(activity+"    "+seconds/60+" min "+seconds%60+" sec");
            }
        });
        Thread worker=Thread.ofPlatform().name(cancellable?"ModOrbit preview":"ModOrbit task").unstarted(()->{
            boolean completed=false;
            try{job.execute();completed=true;}
            catch(Exception e){if(!cancelled){Diagnostics.failure("Background task",e);log("ERROR  "+message(e));}}
            catch(Error failure){log("ERROR  "+failure);throw failure;}
            finally{
                boolean success=completed;
                SwingUtilities.invokeLater(()->{
                    clock.stop();logTimer.stop();previewThread=null;cancelPreview.setVisible(false);
                    if(cancellable&&(!success||cancelled))discard();
                    if(cancelled)log("Preview cancelled. No changes were applied.");
                    else if(cancellable)log("Total elapsed   "+(System.nanoTime()-started)/1_000_000+" ms");
                    flushLog();
                    busy=false;glass.setVisible(false);
                    dashboard.busy(false);
                    Diagnostics.info("Completed success="+success+" cancelled="+cancelled+" elapsedMs="+(System.nanoTime()-started)/1_000_000);
                    updateTargetActions();
                    if(cancelled)status.setText("Preview cancelled. Ready to preview again.");
                    else if(!success)status.setText("Stopped. See the error above.");
                    else if(approved==null)status.setText("Review the report above.");
                });
            }
        });
        if(cancellable){
            previewThread=worker;cancelPreview.setVisible(true);cancelPreview.setEnabled(true);
        }
        clock.start();
        worker.start();
    }
    public static void main(String[] args){
        if(args.length==1&&PreviewWorker.MODE.equals(args[0])){
            try{PreviewWorker.run();}catch(IOException failure){System.err.println(failure);}
            return;
        }
        Diagnostics.start();
        if(args.length>0&&args[0].equals("--smoke")&&System.getProperty("os.name").startsWith("Mac")){
            try{PreviewClient.smoke();}catch(Exception failure){failure.printStackTrace();System.exit(1);}
        }
        SwingUtilities.invokeLater(()->{
            try{
                UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
                Diagnostics.watchUi();
                var app=new ModOrbit();app.setVisible(true);
                if(args.length>0&&args[0].equals("--smoke")){if(args.length>1){
                    app.groups.get(0).doClick();app.groups.getLast().doClick();
                    var img=new java.awt.image.BufferedImage(app.getWidth(),app.getHeight(),1);
                    app.paint(img.createGraphics());javax.imageio.ImageIO.write(img,"png",new File(args[1]));
                }
                app.dispose();System.out.println("GUI initialized");}
            }catch(Exception e){Diagnostics.failure("Startup",e);e.printStackTrace();System.exit(1);}
        });
    }
}
