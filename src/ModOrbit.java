import javax.swing.*;
import javax.swing.border.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.stream.Stream;
import java.io.*;

public class ModOrbit extends JFrame {
    static Color bg=new Color(16,19,21), panel=new Color(30,34,37), white=new Color(230,236,237), green=new Color(85,225,151);
    static final String SELECT_INSTANCE="Select instance…";
    String targetPrompt=SELECT_INSTANCE;
    Path browsedData;
    JComboBox<Target> targets=new JComboBox<>();
    JLabel loaders=new JLabel("Fabric");
    JTextField game=new JTextField(7),build=new JTextField(7),runtime=new JTextField(7);
    List<JToggleButton> groups=new ArrayList<>();
    JTextArea output=new JTextArea(17,70);
    JButton browse=new JButton("Browse…"),preview=new JButton("Preview & verify"),install=new JButton("Install"),bars=new JButton("Import hotbar…"),catalog=new JButton("Inventory"),refresh=new JButton("Refresh");
    JButton checkUpdates=new JButton("Check for updates"),applyUpdates=new JButton("Apply updates");
    JButton options=new JButton("Main options…");
    JButton reviewManaged=new JButton("Review OneClient-managed mods");
    JLabel status=new JLabel(SELECT_INSTANCE);
    JTextField destination=new JTextField(65);
    JPanel controls=new JPanel();
    Installer plan;
    InstallPreset preset;
    ModUpdates updatePlan;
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
            if(categories.isEmpty())return "Select FPS, PvP, QoL or All to preview mods.";
            if(!Target.isSupportedGame(game))return "Choose a supported Minecraft release.";
            if(!Target.validBuild(build))return "Check the Fabric build in OneClient, then refresh.";
            if(!runtime.matches("[0-9]+([.][0-9]+)*([+-].*)?"))
                return target.javaVersion().isBlank()?"Enter the version in Game Java.":"Check Game Java in OneClient, then refresh.";
            return "";
        }
    }
    Selection approved;
    JPanel row(Component... components){
        JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT,7,5));
        for(Component c:components)p.add(c);
        p.setAlignmentX(LEFT_ALIGNMENT);controls.add(p);return p;
    }
    ModOrbit()throws Exception{
        super("Mod-Orbit-Version-5.0");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        getGlassPane().addMouseListener(new MouseAdapter(){});
        addWindowListener(new WindowAdapter(){public void windowClosing(WindowEvent e){if(!busy){discard();dispose();}}});
        var body=new JPanel(new BorderLayout(0,10));body.setBackground(bg);
        body.setBorder(new EmptyBorder(14,16,14,16));setContentPane(body);
        controls.setLayout(new BoxLayout(controls,BoxLayout.Y_AXIS));
        JLabel brand=new JLabel("  ◉   MODORBIT");
        brand.setFont(new Font("SansSerif",Font.BOLD,19));brand.setForeground(green);
        var heading=row(brand,new JLabel("    /    Fabric  •  Java Edition            "),catalog,options,bars);
        heading.setBorder(new MatteBorder(0,0,2,0,green));
        targets.setPreferredSize(new Dimension(360,30));
        var copySettings=new JButton("Settings & FPS copy…");
        copySettings.addActionListener(e->SettingsDialog.show(this));
        var presetButton=new JButton("Apply preset…");
        presetButton.setToolTipText("Review the screenshot values and choose settings for dedicated Fabric instances from 1.16 through 26.4.1.");
        presetButton.addActionListener(e->PresetDialog.show(this));
        row(new JLabel("Target"),targets,browse,refresh,copySettings,presetButton);
        destination.setEditable(false);
        row(new JLabel("Mods"),destination);
        row(new JLabel("Game"),game,new JLabel("Loader"),loaders,new JLabel("Build"),build,new JLabel("Game Java"),runtime);
        var menu=row(new JLabel("Include   "));
        for(String cat:Stream.concat(Resolver.CATEGORIES.stream(),Stream.of("All")).toList()){
            var b=new JToggleButton(cat);groups.add(b);menu.add(b);
            if(cat.equals("All"))b.setToolTipText("FPS, PvP and QoL. Excludes Mouse Tweaks and Better Block Entities.");
            b.addItemListener(e->inputsChanged());
        }
        menu.add(preview);menu.add(install);install.setBackground(green);install.setForeground(Color.BLACK);install.setEnabled(false);
        row(new JLabel("Installed mods"),checkUpdates,applyUpdates,reviewManaged);
        body.add(controls,BorderLayout.NORTH);
        output.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));output.setEditable(false);
        output.setBackground(bg);output.setForeground(white);output.setMargin(new Insets(10,10,10,10));
        logTimer.setRepeats(false);
        output.setLineWrap(true);output.setWrapStyleWord(true);
        body.add(new JScrollPane(output));status.setForeground(green);
        var footer=new JPanel(new BorderLayout(10,0));footer.setOpaque(false);
        footer.add(status,BorderLayout.CENTER);
        cancelPreview.setVisible(false);
        cancelPreview.addActionListener(e->{
            if(previewThread==null||cancelled)return;
            cancelled=true;
            cancelPreview.setEnabled(false);
            status.setText("Cancelling preview… Waiting for active reads to finish.");
            previewThread.interrupt();
        });
        footer.add(cancelPreview,BorderLayout.EAST);body.add(footer,BorderLayout.SOUTH);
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
            fc.setDialogTitle("Choose OneClient data, clusters, or a registered instance");
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            try{
                Path data=browsedData!=null?browsedData:OneClient.defaultData();
                if(data!=null && Files.isDirectory(data.resolve(OneClient.CLUSTERS)))
                    fc.setCurrentDirectory(data.resolve(OneClient.CLUSTERS).toFile());
            }catch(IOException ignored){}
            if(fc.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)try{
                Path chosen=fc.getSelectedFile().toPath().toAbsolutePath().normalize();
                if(!chosen.equals(chosen.toRealPath()))throw new IOException("Choose the original OneClient folder.");
                Path data=chosen;
                boolean single=false;
                if(!OneClient.isData(data)){
                    if(chosen.endsWith(OneClient.CLUSTERS))data=chosen.getParent();
                    else if(chosen.getParent()!=null&&chosen.getParent().endsWith(OneClient.CLUSTERS)){
                        data=chosen.getParent().getParent();
                        single=true;
                    }else throw new IOException("Choose a OneClient data folder, clusters folder or registered instance.");
                }
                if(data==null||!OneClient.isData(data))throw new IOException("This folder has no OneClient registry.");
                var found=OneClient.discover(data);
                if(found.isEmpty())throw new IOException("No registered OneClient instances in this folder.");
                Target selected=single?found.stream().filter(t->chosen.equals(t.root())).findFirst()
                    .orElseThrow(()->new IOException("This instance is not registered with OneClient.")):null;
                browsedData=data;
                showInstances(found,selected);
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
        catalog.addActionListener(e->{try{discard();inventory();updateTargetActions();}catch(Exception ex){error(ex);}});
        bars.addActionListener(e->hotbar());
        reviewManaged.addActionListener(e->{
            var target=(Target)targets.getSelectedItem();
            if(target==null)return;
            discard();
            output.setText("");
            runTask(()->log(UpdateOwnership.preview(target).review(target)));
        });
        checkUpdates.addActionListener(e->{try{previewUpdates(selection());}catch(Exception ex){error(ex);}});
        applyUpdates.addActionListener(e->{try{applyUpdates(selection());}catch(Exception ex){error(ex);}});
        preview.addActionListener(e->{try{preview(selection());}catch(Exception ex){error(ex);}});
        install.addActionListener(e->{try{
            SettingsInventory.requireGameClosed();
            Selection selected=selection();
            if(!selected.equals(approved))throw new IOException("Selection changed. Preview again");
            if(!selected.target.installIssue().isBlank())throw new IOException(selected.target.installIssue());
            if(yes("Install "+(plan.files.size()-plan.reused.size())+" new JARs into "+plan.mods+"?\n"+
                   preset.details()+"\nKeep Minecraft closed. Existing mods stay untouched.")){
                runTask(()->{
                    try{
                        preset.guard(selected.target);
                        plan.install();
                        try{preset.apply(selected.target,this::log);}
                        catch(Exception failure){throw new IOException("Mod installation finished. Preset incomplete. "+message(failure),failure);}
                    }finally{SwingUtilities.invokeLater(this::discard);}
                });
            }
        }catch(Exception ex){error(ex);}});
        Theme.install(this);inventory();refreshTargets();pack();setMinimumSize(getSize());setLocationRelativeTo(null);
    }
    void showInstances(List<Target> found,Target previous){
        discard();
        targetPrompt=found.isEmpty()?"No instances found. Browse for OneClient…":SELECT_INSTANCE;
        targets.removeAllItems();
        for(Target t:found)if(t.oneClientData()!=null)targets.addItem(t);
        targets.setSelectedIndex(targets.getItemCount()==1?0:-1);
        if(previous!=null)for(int i=0;i<targets.getItemCount();i++){
            Target t=targets.getItemAt(i);
            if(t.root().equals(previous.root())&&t.clusterId().equals(previous.clusterId())){
                targets.setSelectedIndex(i);break;
            }
        }
        select();
        targets.repaint();
        if(targets.getItemCount()==0)status.setText(targetPrompt);
    }
    void refreshTargets(){
        Target previous=(Target)targets.getSelectedItem();
        try{
            Path data=browsedData!=null?browsedData:OneClient.defaultData();
            showInstances(data==null?List.of():OneClient.discover(data),previous);
            if(targets.getItemCount()>0&&output.getText().startsWith("OneClient discovery failed"))inventory();
        }catch(Exception ex){
            showInstances(List.of(),null);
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
        game.setText(t==null?"":t.game());runtime.setText(t==null?"":t.javaVersion());build.setText(t==null?"":t.build());
        loaders.setText(t==null?"—":t.loader().isBlank()?"Fabric":t.loader());
        destination.setText(t==null||t.mods()==null?"":t.mods().toString());
        destination.setCaretPosition(0);
        game.setEditable(t!=null&&t.game().isBlank());
        build.setEditable(t!=null&&t.build().isBlank()&&t.oneClientData()==null);
        runtime.setEditable(t!=null&&(t.oneClientData()==null||t.javaVersion().isBlank()));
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
        boolean available=t!=null&&t.issue().isBlank();
        String issue=inputs.previewIssue();
        preview.setEnabled(issue.isEmpty());
        preview.setToolTipText(issue.isEmpty()?null:issue);
        bars.setEnabled(available&&t.hotbarRoot()!=null&&(t.game().isBlank()||PresetVersions.id(t.game())>0));
        install.setEnabled(available&&issue.isEmpty()&&t.installIssue().isBlank()&&inputs.equals(approved)&&
            plan!=null&&preset!=null&&(plan.files.size()>plan.reused.size()||PresetVersions.id(t.game())>0&&t.oneClientData()!=null));
        checkUpdates.setEnabled(available&&t.oneClientData()!=null&&t.installIssue().isBlank());
        reviewManaged.setEnabled(t!=null&&t.oneClientData()!=null);
        applyUpdates.setEnabled(false);
        applyUpdates.setToolTipText("Preview only. Safe conditional replacement is unavailable.");
        if(t==null)status.setText(targetPrompt);
        else if(!issue.isEmpty())status.setText(issue);
        else if(!t.installIssue().isBlank())status.setText(t.installIssue());
        else if(install.isEnabled())status.setText("Review the preview before installing.");
        else if(approved!=null)status.setText("No new mods to install. Review the preview.");
        else status.setText("Ready to preview.");
    }

    void inventory()throws Exception{
        var entries=Resolver.catalogEntries();
        output.setText("INVENTORY   /   "+entries.size()+" entries\n\n"+
            "OneClient can stay open. Keep Minecraft closed.\n\n");
        for(Json m:entries)output.append(String.format("%-7s %-27s %s%s%n",m.str("category"),m.str("name"),m.str("version"),
            Resolver.blockedName(Resolver.id(m)).isEmpty()?"":"   SKIP  Download blocked"));
        output.setCaretPosition(0);
    }

    Selection currentInputs(){
        return new Selection((Target)targets.getSelectedItem(),game.getText().trim(),"fabric",
            build.getText().trim(),runtime.getText().trim(),
            groups.stream().filter(AbstractButton::isSelected).map(AbstractButton::getText).toList());
    }
    Selection selection()throws Exception{
        Selection s=currentInputs();
        if(s.target==null)throw new IOException("Choose a target");
        s.target.revalidate();
        if(!Target.isSupportedGame(s.game))throw new IOException("Enter an exact release, 1.16 or later");
        return s;
    }
    void preview(Selection s)throws Exception{
        String issue=s.previewIssue();
        if(!issue.isEmpty())throw new IOException(issue);
        discard();output.setText(s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n");
        runPreview(()->{
            s.target.revalidate();
            Installer p=new Installer(s.target,s.game,s.loader,this::log);
            try(var workers=p.workers){
                p.parallelChecks(this::log);
                p.loaderVersion=s.build;p.javaVersion=s.runtime;
                if(p.favoritaTarget())log(p.favoritaReport(p.existing.values()));
                if(s.target.oneClientData()!=null)p.bindOwnership(UpdateOwnership.preview(s.target));
                p.verifyGame();
                Map<String,String> labels=new HashMap<>();
                for(Json m:Resolver.selection(s.categories)){
                    String id=Resolver.id(m);labels.put(id,m.str("name"));
                    log(m.str("category")+"  "+m.str("name")+"   "+id);p.add(id,"");
                }
                p.prepare();
                PreviewWork.checkpoint();
                p.failed.forEach((k,v)->log("SKIP   "+labels.getOrDefault(k,k)+" ["+k+"]  "+v));
                p.reused.forEach(k->log("PRESERVED   "+k+"   Identical verified active JAR"));
                p.files.forEach((k,f)->{if(!p.reused.contains(k))log("STAGED  "+labels.getOrDefault(k,"dependency")+"  "+f.name()+"  "+f.version());});
                log("\nPREVIEW   "+(p.files.size()-p.reused.size())+" staged (runtime untested)   /   "+p.failed.size()+" skipped   /   "+p.mods);
                if(!s.target.installIssue().isBlank())log(s.target.installIssue());
                preset=InstallPreset.preview(s.target,this::log);
                log("ON INSTALL   "+preset.details());
                plan=p;approved=s;
            }catch(Exception|Error ex){p.close();throw ex;}
        });
    }
    void previewUpdates(Selection s)throws IOException{
        if(s.target.oneClientData()==null||!s.target.installIssue().isBlank())
            throw new IOException("Select an initialized OneClient Fabric cluster.");
        discard();
        output.setText("EXISTING MODS   /   "+s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n\n");
        runPreview(()->{
            ModUpdates updates=new ModUpdates(s.target,s.runtime,this::log);
            try(var workers=updates.workers){
                updates.parallelChecks(this::log);
                updates.preview();
                log("Preview only. Safe conditional replacement is unavailable.");
                updatePlan=updates;
            }catch(Exception|Error ex){updates.close();throw ex;}
        });
    }

    void applyUpdates(Selection s)throws IOException{
        ModUpdates updates=updatePlan;
        if(updates==null||!s.target.equals(updates.target)||!s.runtime.equals(updates.javaVersion))
            throw new IOException("Selection changed. Check for updates again.");
        if(yes("Replace "+updates.changes.size()+" verified JAR(s) in "+updates.mods+
            "?\nClose Minecraft and OneClient first. Backups will be saved next to the mods folder.")){
            runTask(()->{try{updates.apply();}finally{SwingUtilities.invokeLater(this::discard);}});
        }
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
        if(plan!=null)try{plan.close();}catch(IOException ex){log(ex.toString());}
        if(updatePlan!=null)try{updatePlan.close();}catch(IOException ex){log(ex.toString());}
        plan=null;preset=null;approved=null;updatePlan=null;
        install.setEnabled(false);applyUpdates.setEnabled(false);
    }
    boolean yes(String text){return JOptionPane.showConfirmDialog(this,text,"ModOrbit",JOptionPane.YES_NO_OPTION)==0;}
    static String message(Exception ex){
        return ex instanceof IOException&&ex.getMessage()!=null&&!ex.getMessage().isBlank()?ex.getMessage():ex.toString();
    }
    void error(Exception ex){JOptionPane.showMessageDialog(this,message(ex),"ModOrbit",JOptionPane.ERROR_MESSAGE);}
    void log(String text){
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
        for(Component row:controls.getComponents())for(Component c:((Container)row).getComponents())c.setEnabled(false);
        long started=System.nanoTime();
        var clock=new javax.swing.Timer(1000,e->{
            if(busy&&!cancelled&&previewThread!=null){
                long seconds=(System.nanoTime()-started)/1_000_000_000L;
                status.setText("Checking mods…    "+seconds/60+" min "+seconds%60+" sec");
            }
        });
        Thread worker=Thread.ofPlatform().name(cancellable?"ModOrbit preview":"ModOrbit task").unstarted(()->{
            boolean completed=false;
            try{job.execute();completed=true;}
            catch(Exception e){if(!cancelled)log("ERROR  "+message(e));}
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
                    for(Component row:controls.getComponents())for(Component c:((Container)row).getComponents())c.setEnabled(true);
                    updateTargetActions();
                    if(cancelled)status.setText("Preview cancelled. Ready to preview again.");
                    else if(!success)status.setText("Stopped. See the error above.");
                    else if(approved==null)status.setText("Review the report above.");
                });
            }
        });
        if(cancellable){
            previewThread=worker;cancelPreview.setVisible(true);cancelPreview.setEnabled(true);clock.start();
        }
        worker.start();
    }
    public static void main(String[] args){
        SwingUtilities.invokeLater(()->{
            try{
                UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
                var app=new ModOrbit();app.setVisible(true);
                if(args.length>0&&args[0].equals("--smoke")){if(args.length>1){
                    app.groups.get(0).doClick();app.groups.getLast().doClick();
                    var img=new java.awt.image.BufferedImage(app.getWidth(),app.getHeight(),1);
                    app.paint(img.createGraphics());javax.imageio.ImageIO.write(img,"png",new File(args[1]));
                }
                app.dispose();System.out.println("GUI initialized");}
            }catch(Exception e){e.printStackTrace();System.exit(1);}
        });
    }
}
