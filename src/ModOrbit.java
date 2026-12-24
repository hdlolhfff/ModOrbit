import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.stream.Stream;
import java.io.*;

public class ModOrbit extends JFrame {
    static final String VERSION = "3.2";
    static Color bg=new Color(16,19,21), panel=new Color(30,34,37), white=new Color(230,236,237), green=new Color(85,225,151);
    JComboBox<Target> targets=new JComboBox<>();
    JLabel loaders=new JLabel("—");
    JTextField game=new JTextField(7),build=new JTextField(7),runtime=new JTextField(7);
    List<JToggleButton> groups=new ArrayList<>();
    JTextArea output=new JTextArea(17,70);
    JButton browse=new JButton("Browse…"),preview=new JButton("Preview & verify"),install=new JButton("Install"),bars=new JButton("Import hotbar…"),catalog=new JButton("Inventory"),refresh=new JButton("Refresh");
    JButton checkUpdates=new JButton("Check for updates"),applyUpdates=new JButton("Apply updates");
    JButton reviewManaged=new JButton("Review OneClient-managed mods");
    JLabel status=new JLabel("Choose a target and one or more groups");
    JTextField destination=new JTextField(65), gameDestination=new JTextField(65);
    JPanel controls=new JPanel();
    Installer plan;
    GameDefaults.Prepared settingsPlan;
    ModUpdates updatePlan;
    boolean busy;
    record Selection(Target target,String game,String loader,String build,String runtime,List<String> categories){}
    Selection approved;
    String discoverySummary = "";
    final Set<Path> confirmedFabric = new HashSet<>();
    JPanel row(Component... components){
        JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT,7,5));
        for(Component c:components)p.add(c);
        p.setAlignmentX(LEFT_ALIGNMENT);controls.add(p);return p;
    }
    ModOrbit()throws Exception{
        super("ModOrbit " + VERSION);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter(){public void windowClosing(WindowEvent e){if(!busy){discard();dispose();}}});
        var body=new JPanel(new BorderLayout(0,10));body.setBackground(bg);
        body.setBorder(new EmptyBorder(14,16,14,16));setContentPane(body);
        controls.setLayout(new BoxLayout(controls,BoxLayout.Y_AXIS));
        JLabel brand=new JLabel("  ◉   MODORBIT");
        brand.setFont(new Font("SansSerif",Font.BOLD,19));brand.setForeground(green);
        var heading=row(brand,new JLabel("    /    Java Edition   •   " + VERSION + "                "),catalog,bars);
        heading.setBorder(new MatteBorder(0,0,2,0,green));
        targets.setPreferredSize(new Dimension(590,30));
        row(new JLabel("Target"),targets,browse,refresh);
        destination.setEditable(false);
        row(new JLabel("Mods"),destination);
        gameDestination.setEditable(false);
        row(new JLabel("Game folder"),gameDestination);
        row(new JLabel("Game"),game,new JLabel("Loader"),loaders,new JLabel("Build"),build,new JLabel("Game Java"),runtime);
        var menu=row(new JLabel("Include   "));
        for(String cat:Stream.concat(Resolver.CATEGORIES.stream(),Stream.of("All")).toList()){
            var b=new JToggleButton(cat);groups.add(b);menu.add(b);
            b.addActionListener(e->{b.setForeground(b.isSelected()?Color.BLACK:white);b.setBackground(b.isSelected()?green:panel);});
        }
        menu.add(preview);menu.add(install);install.setBackground(green);install.setForeground(Color.BLACK);install.setEnabled(false);
        row(new JLabel("Installed mods"),checkUpdates,applyUpdates,reviewManaged);
        body.add(controls,BorderLayout.NORTH);
        output.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));output.setEditable(false);
        output.setBackground(bg);output.setForeground(white);output.setMargin(new Insets(10,10,10,10));
        output.setLineWrap(true);output.setWrapStyleWord(true);
        body.add(new JScrollPane(output));status.setForeground(green);body.add(status,BorderLayout.SOUTH);
        targets.addActionListener(e->select());
        refresh.addActionListener(e->refreshTargets());
        browse.addActionListener(e->{
            JFileChooser fc=new JFileChooser();
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            try{
                Path data=OneClient.defaultData();
                if(data!=null && Files.isDirectory(data.resolve(OneClient.CLUSTERS)))
                    fc.setCurrentDirectory(data.resolve(OneClient.CLUSTERS).toFile());
            }catch(IOException ignored){}
            if(fc.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)try{
                var found=Target.browse(fc.getSelectedFile().toPath());
                if(found.isEmpty())throw new IOException("No registered OneClient clusters in this folder.");
                for(Target t:found){
                    if(t.oneClientData()==null && t.loader().isBlank()){
                        if(!yes("No launcher metadata was found. Is this the game folder of a standalone Fabric installation?\n"+t.root()))
                            return;
                        confirmedFabric.add(t.root());
                    }
                    for(int i=targets.getItemCount()-1;i>=0;i--)
                        if(targets.getItemAt(i).root().equals(t.root()))targets.removeItemAt(i);
                    targets.addItem(t);
                }
                targets.setSelectedItem(found.size()==1?found.getFirst():null);
            }catch(Exception ex){error(ex);}
        });
        catalog.addActionListener(e->{try{discard();inventory();}catch(Exception ex){error(ex);}});
        bars.addActionListener(e->hotbar());
        reviewManaged.addActionListener(e->{
            var target=(Target)targets.getSelectedItem();
            if(target==null)return;
            discard();
            output.setText("");
            runTask(()->log(UpdateOwnership.read(target).review(target)));
        });
        checkUpdates.addActionListener(e->{try{previewUpdates(selection());}catch(Exception ex){error(ex);}});
        applyUpdates.addActionListener(e->{try{applyUpdates(selection());}catch(Exception ex){error(ex);}});
        preview.addActionListener(e->{try{preview(selection());}catch(Exception ex){error(ex);}});
        install.addActionListener(e->{try{
            Selection selected=selection();
            if(!selected.equals(approved))throw new IOException("Selection changed. Preview again");
            if(!selected.target.installIssue().isBlank())throw new IOException(selected.target.installIssue());
            Installer pending=plan;
            GameDefaults.Prepared settings=settingsPlan;
            int mods=pending.files.size()-pending.reused.size();
            String message="Install "+mods+" active JAR(s) into "+pending.mods+"?";
            if(!settings.changes().isEmpty()){
                message+="\nInstall "+String.join(", ",settings.changes().stream().map(UpdateFiles.Replacement::name).toList())+
                    " in "+settings.directory()+". Existing game files will be backed up.";
                if(selected.target.sharesGameRoot())message+="\nOther OneClient clusters share this game folder.";
            }
            if(yes(message+"\nClose Minecraft first. OneClient can stay open. Keep the selected instance idle.")){
                runTask(()->{
                    try{
                        selected.target.revalidate();
                        pending.verifyInstallTarget();
                        settings.install(selected.target::revalidate,this::log);
                        if(mods>0)pending.install();
                    }finally{SwingUtilities.invokeLater(this::discard);}
                });
            }
        }catch(Exception ex){error(ex);}});
        Theme.install(this);inventory();refreshTargets();pack();setMinimumSize(getSize());setLocationRelativeTo(null);
    }
    void refreshTargets(){
        discard();
        Target previous=(Target)targets.getSelectedItem();
        targets.removeAllItems();
        String problem="";
        try{
            Path data=OneClient.defaultData();
            if(data!=null)for(Target t:OneClient.discover(data))targets.addItem(t);
        }catch(Exception ex){problem="OneClient discovery: "+ex.getMessage();}
        int count=targets.getItemCount();
        int ready=0;
        for(int i=0;i<count;i++){
            Target t=targets.getItemAt(i);
            if(t.issue().isBlank() && t.installIssue().isBlank())ready++;
            if(t.clusterId().isBlank() && problem.isBlank())problem=t.issue();
        }
        var prism=Target.findPrism();
        for(Target t:prism)targets.addItem(t);
        discoverySummary="OneClient: "+count+" found, "+ready+" ready    /    Prism: "+prism.size()+" found";
        if(count==0 && problem.isBlank() && OneClient.config()!=null)
            problem="Browse to OneClient's data folder if it was moved.";
        if(!problem.isBlank())discoverySummary+="    /    "+problem;
        targets.setToolTipText(discoverySummary);
        targets.setSelectedIndex(targets.getItemCount()==1?0:-1);
        if(previous!=null)for(int i=0;i<targets.getItemCount();i++){
            if(targets.getItemAt(i).root().equals(previous.root())){targets.setSelectedIndex(i);break;}
        }
        select();
        if(!problem.isBlank())status.setText(discoverySummary);
    }

    void select(){
        discard();
        Target t=(Target)targets.getSelectedItem();
        game.setText(t==null?"":t.game());runtime.setText(t==null?"":t.javaVersion());build.setText(t==null?"":t.build());
        loaders.setText(t==null?"—":t.loader().isBlank()?(confirmedFabric.contains(t.root())?"Fabric":"Unknown"):t.loader());
        destination.setText(t==null||t.mods()==null?"":t.mods().toString());
        destination.setCaretPosition(0);
        gameDestination.setText(t==null||t.gameRoot()==null?"":t.gameRoot()+(t.sharesGameRoot()?"  (shared)":""));
        gameDestination.setCaretPosition(0);
        game.setEditable(t!=null&&t.oneClientData()==null&&t.game().isBlank());
        build.setEditable(t!=null&&t.build().isBlank()&&t.oneClientData()==null);
        runtime.setEditable(t!=null&&(t.oneClientData()==null||t.javaVersion().isBlank()));
        updateTargetActions();
    }

    void updateTargetActions(){
        Target t=(Target)targets.getSelectedItem();
        boolean available=t!=null&&t.issue().isBlank();
        preview.setEnabled(available);
        bars.setEnabled(available&&t.installIssue().isBlank()&&t.hotbarRoot()!=null&&(t.game().isBlank()||t.game().equals("1.21.11")));
        install.setEnabled(available&&t.installIssue().isBlank()&&plan!=null&&(plan.files.size()>plan.reused.size()||!settingsPlan.changes().isEmpty()));
        checkUpdates.setEnabled(available&&t.oneClientData()!=null&&t.installIssue().isBlank());
        reviewManaged.setEnabled(available&&t.oneClientData()!=null&&!t.clusterId().isBlank());
        applyUpdates.setEnabled(checkUpdates.isEnabled()&&updatePlan!=null&&!updatePlan.changes.isEmpty());
        status.setText(t==null?discoverySummary:
            !t.issue().isBlank()?t.issue():!t.installIssue().isBlank()?t.installIssue():"Choose groups to install or check installed mods for updates");
    }

    void inventory()throws Exception{
        var entries=Resolver.inventory();
        output.setText("INVENTORY   /   "+entries.size()+" entries\n\n"+
            "Every preset includes bundled game files when compatible. Preview verifies candidate JARs in temporary storage.\n\n");
        for(Json m:entries)output.append(String.format("%-7s %-27s %s%n",m.str("category"),m.str("name"),m.str("version")));
        output.setCaretPosition(0);
    }

    Selection selection()throws Exception{
        Target t=(Target)targets.getSelectedItem();if(t==null)throw new IOException("Choose a target");
        t.revalidate();
        String g=game.getText().trim();
        if(!Target.isSupportedGame(g))throw new IOException("Enter an exact release, 1.16 or later");
        String loader=t.loader();
        if(loader.isBlank() && t.oneClientData()==null && confirmedFabric.contains(t.root()))loader="fabric";
        if(!Target.supportedCombination(g,loader))throw new IOException("Unknown or unsupported loader and game version.");
        return new Selection(t,g,loader,build.getText().trim(),runtime.getText().trim(),groups.stream().filter(AbstractButton::isSelected).map(AbstractButton::getText).toList());
    }
    Installer newInstaller(Selection s)throws IOException{
        return new Installer(s.target.mods().getParent(),s.game,s.loader,this::log,s.target.oneClientData());
    }

    void preview(Selection s)throws Exception{
        if(s.categories.isEmpty()||!Target.loaderBuild(s.build)||!s.runtime.matches("[0-9]+([.][0-9]+)*([+-].*)?"))throw new IOException("Select groups and specify loader build and game Java");
        discard();output.setText(s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n");
        runTask(()->{
            s.target.revalidate();
            Installer p=newInstaller(s);
            try{
                p.loaderVersion=s.build;p.javaVersion=s.runtime;p.languageVersion=s.target.languageBuild();
                var defaults=GameDefaults.prepare(s.target,s.game,p.stage,p.hasProtectedMods());
                if(s.target.sharesGameRoot())log("Shared OneClient game folder: "+s.target.gameRoot());
                defaults.report().forEach(this::log);
                p.verifyGame();
                Map<String,String> labels=new HashMap<>();
                for(Json m:Resolver.inventory())if(s.categories.contains("All")||s.categories.contains(m.str("category"))){
                    String id=Resolver.id(m);labels.put(id,m.str("name"));
                    log(m.str("category")+"  "+m.str("name")+"   "+id);p.add(id,"");
                }
                p.prepare();
                p.failed.forEach((k,v)->log("SKIP   "+labels.getOrDefault(k,k)+" ["+k+"]  "+v));
                p.reused.forEach(k->log("PRESERVED   "+k+"   Identical verified active JAR"));
                p.files.forEach((k,f)->{if(!p.reused.contains(k))log("READY  "+labels.getOrDefault(k,"dependency")+"  "+f.name()+"  "+f.version());});
                log("\nPREVIEW   "+(p.files.size()-p.reused.size())+" ready   /   "+p.failed.size()+" skipped   /   "+p.mods);
                if(!s.target.installIssue().isBlank())log(s.target.installIssue());
                settingsPlan=defaults;plan=p;approved=s;
            }catch(Exception ex){p.close();throw ex;}
        });
    }
    void previewUpdates(Selection s)throws IOException{
        if(s.target.oneClientData()==null||!s.target.installIssue().isBlank())
            throw new IOException("Select an initialized, supported OneClient cluster.");
        discard();
        output.setText("EXISTING MODS   /   "+s.target.mods()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n\n");
        runTask(()->{
            ModUpdates updates=new ModUpdates(s.target,s.runtime,this::log);
            try{
                updates.preview();
                updatePlan=updates;
            }catch(Exception ex){updates.close();throw ex;}
        });
    }

    void applyUpdates(Selection s)throws IOException{
        ModUpdates updates=updatePlan;
        if(updates==null||!s.target.equals(updates.target)||!s.runtime.equals(updates.javaVersion))
            throw new IOException("Selection changed. Check for updates again.");
        if(yes("Replace "+updates.changes.size()+" verified JAR(s) in "+updates.mods+
            "?\nClose Minecraft first. OneClient can stay open. Keep the selected instance idle. Backups will be saved next to the mods folder.")){
            runTask(()->{try{updates.apply();}finally{SwingUtilities.invokeLater(this::discard);}});
        }
    }

    void hotbar(){
        try{
            Selection s=selection();
            if(!s.target.installIssue().isBlank())throw new IOException(s.target.installIssue());
            Path root=s.target.hotbarRoot();
            if(root==null)throw new IOException("Choose a target with a dedicated game folder for hotbar import.");
            var fc=new JFileChooser();
            if(fc.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
            Path source=fc.getSelectedFile().toPath();
            if(yes("Import "+source+" into "+root+"?\n1.21.11 only. Existing hotbars remain active with a backup and separate candidate."))
                runTask(()->{s.target.revalidate();log(Installer.hotbar(source,root,s.game));});
        }catch(Exception ex){error(ex);}
    }
    void discard(){
        if(plan!=null)try{plan.close();}catch(IOException ex){log(ex.toString());}
        if(updatePlan!=null)try{updatePlan.close();}catch(IOException ex){log(ex.toString());}
        plan=null;settingsPlan=null;approved=null;updatePlan=null;
        install.setEnabled(false);applyUpdates.setEnabled(false);
    }
    boolean yes(String text){return JOptionPane.showConfirmDialog(this,text,"ModOrbit",JOptionPane.YES_NO_OPTION)==0;}
    void error(Exception ex){JOptionPane.showMessageDialog(this,ex.toString(),"ModOrbit",JOptionPane.ERROR_MESSAGE);}
    void log(String text){SwingUtilities.invokeLater(()->{output.append(text+"\n");output.setCaretPosition(output.getDocument().getLength());});}
    interface Job{void execute()throws Exception;}
    void runTask(Job job){
        busy=true;status.setText("Working…   Keep ModOrbit open");
        var glass=(JComponent)getGlassPane();glass.addMouseListener(new MouseAdapter(){});glass.setVisible(true);
        controls.setVisible(true);for(Component row:controls.getComponents())for(Component c:((Container)row).getComponents())c.setEnabled(false);
        Thread.startVirtualThread(()->{
            try{job.execute();}catch(Exception e){log("ERROR  "+e);}
            finally{SwingUtilities.invokeLater(()->{
                busy=false;glass.setVisible(false);
                for(Component row:controls.getComponents())for(Component c:((Container)row).getComponents())c.setEnabled(true);

                updateTargetActions();
                if(status.getText().equals("Choose groups to install or check installed mods for updates"))status.setText("Finished    /    Review the report above");
            });}
        });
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
