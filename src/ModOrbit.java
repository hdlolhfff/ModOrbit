import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.io.*;

public class ModOrbit extends JFrame {
    static Color bg=new Color(16,19,21), panel=new Color(30,34,37), white=new Color(230,236,237), green=new Color(85,225,151);
    JComboBox<Target> targets=new JComboBox<>();
    JLabel loaders=new JLabel("Fabric");
    JTextField game=new JTextField(7),build=new JTextField(7),runtime=new JTextField(7);
    List<JToggleButton> groups=new ArrayList<>();
    JTextArea output=new JTextArea(17,70);
    JButton browse=new JButton("Browse…"),preview=new JButton("Preview & verify"),install=new JButton("Install"),bars=new JButton("Import hotbar…"),catalog=new JButton("Inventory");
    JLabel status=new JLabel("Choose a target and one or more groups");
    JPanel controls=new JPanel();
    Installer plan;
    boolean busy;
    record Selection(Target target,String game,String loader,String build,String runtime,List<String> categories){}
    Selection approved;
    JPanel row(Component... components){
        JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT,7,5));
        for(Component c:components)p.add(c);
        p.setAlignmentX(LEFT_ALIGNMENT);controls.add(p);return p;
    }
    ModOrbit()throws Exception{
        super("ModOrbit");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter(){public void windowClosing(WindowEvent e){if(!busy){discard();dispose();}}});
        var body=new JPanel(new BorderLayout(0,10));body.setBackground(bg);
        body.setBorder(new EmptyBorder(14,16,14,16));setContentPane(body);
        controls.setLayout(new BoxLayout(controls,BoxLayout.Y_AXIS));
        JLabel brand=new JLabel("  ◉   MODORBIT");
        brand.setFont(new Font("SansSerif",Font.BOLD,19));brand.setForeground(green);
        var heading=row(brand,new JLabel("    /    Fabric  •  Java Edition                                 "),catalog,bars);
        heading.setBorder(new MatteBorder(0,0,2,0,green));
        targets.setPreferredSize(new Dimension(590,30));
        row(new JLabel("Target"),targets,browse);
        row(new JLabel("Game"),game,new JLabel("Loader"),loaders,new JLabel("Build"),build,new JLabel("Game Java"),runtime);
        var menu=row(new JLabel("Include   "));
        for(String cat:List.of("FPS","PvP","QoL","Hacks","All")){
            var b=new JToggleButton(cat);groups.add(b);menu.add(b);
            b.addActionListener(e->{b.setForeground(b.isSelected()?Color.BLACK:white);b.setBackground(b.isSelected()?green:panel);});
        }
        menu.add(preview);menu.add(install);install.setBackground(green);install.setForeground(Color.BLACK);install.setEnabled(false);
        body.add(controls,BorderLayout.NORTH);
        output.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));output.setEditable(false);
        output.setBackground(bg);output.setForeground(white);output.setMargin(new Insets(10,10,10,10));
        output.setLineWrap(true);output.setWrapStyleWord(true);
        body.add(new JScrollPane(output));status.setForeground(green);body.add(status,BorderLayout.SOUTH);
        var detected=Target.find();
        for(Target t:detected)targets.addItem(t);
        targets.setSelectedIndex(detected.size()==1?0:-1);
        targets.addActionListener(e->select());select();
        browse.addActionListener(e->{
            JFileChooser fc=new JFileChooser();fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if(fc.showOpenDialog(this)==0)try{
                var t=Target.open(fc.getSelectedFile().toPath());targets.addItem(t);targets.setSelectedItem(t);
            }catch(Exception ex){error(ex);}
        });
        catalog.addActionListener(e->{try{inventory();}catch(Exception ex){error(ex);}});
        bars.addActionListener(e->hotbar());
        preview.addActionListener(e->{try{preview(selection());}catch(Exception ex){error(ex);}});
        install.addActionListener(e->{try{
            if(!selection().equals(approved))throw new IOException("Selection changed. Preview again");
            if(yes("Install "+(plan.files.size()-plan.reused.size())+" active JARs into "+plan.mods+"?\nClose Minecraft first. Existing files stay untouched.")){
                runTask(()->{try{plan.install();}finally{SwingUtilities.invokeLater(this::discard);}});
            }
        }catch(Exception ex){error(ex);}});
        Theme.install(this);inventory();pack();setMinimumSize(getSize());setLocationRelativeTo(null);
    }
    void select(){
        Target t=(Target)targets.getSelectedItem();
        game.setText(t==null?"":t.game());runtime.setText(t==null?"":t.javaVersion());build.setText(t==null?"":t.build());
        loaders.setText(t==null||t.loader().isBlank()?"Fabric":t.loader());
        game.setEditable(t!=null&&t.game().isBlank());
        build.setEditable(t!=null&&t.build().isBlank());
    }
    void inventory()throws Exception{
        output.setText("SOURCE    hacks   /   1.21.11   /   Fabric     •     79 entries\n\n"+
            "All includes formerly disabled mods as ACTIVE candidates.\n"+
            "Preview downloads and checks JARs in temporary storage.\nConfirm the target and game Java version. Close Minecraft before installing.\n\n");
        for(Json m:Resolver.inventory())output.append(String.format("%-7s %-27s %s%s%n",m.str("category"),m.str("name"),m.str("filename").endsWith(".disabled")?"[DISABLED]  ":"",m.str("version")));
        output.setCaretPosition(0);
    }
    static String label(Json m){return String.format("%-6s  %-25s  %s",m.str("category"),m.str("name"),m.str("filename").endsWith(".disabled")?"[SOURCE DISABLED → ACTIVE REQUEST]":"");}
    Selection selection()throws Exception{
        Target t=(Target)targets.getSelectedItem();if(t==null)throw new IOException("Choose a target");
        t.writable();
        if(!t.loader().isEmpty()&&!t.loader().equals("fabric"))throw new IOException("Only Fabric is supported");
        if(!Target.open(t.root()).equals(t))throw new IOException("Instance changed. Browse again");
        String g=game.getText().trim();
        if(!g.matches("(1\\.(1[6-9]|[2-9][0-9])|2[6-9]\\.[0-9]+|[3-9][0-9]\\.[0-9]+)(\\.[0-9]+)?"))throw new IOException("Enter an exact release, 1.16 or later");
        return new Selection(t,g,"fabric",build.getText().trim(),runtime.getText().trim(),groups.stream().filter(AbstractButton::isSelected).map(AbstractButton::getText).toList());
    }
    void preview(Selection s)throws Exception{
        if(s.categories.isEmpty()||!s.build.matches("[0-9]+([.][0-9]+)+")||!s.runtime.matches("[0-9]+([.][0-9]+)*([+-].*)?"))throw new IOException("Select groups and specify loader build and game Java");
        discard();output.setText(s.target.root()+"\n"+s.game+"   "+s.loader+" "+s.build+"   Java "+s.runtime+"\n");
        runTask(()->{
            Installer p=new Installer(s.target.root(),s.game,s.loader,this::log);
            try{
                p.loaderVersion=s.build;p.javaVersion=s.runtime;
                p.verifyGame();
                Map<String,String> labels=new HashMap<>();
                for(Json m:Resolver.inventory())if(s.categories.contains("All")||s.categories.contains(m.str("category"))){
                    String id=Resolver.id(m);labels.put(id,m.str("name"));
                    log(label(m)+"   "+id);p.add(id,"");
                }
                p.prepare();
                p.failed.forEach((k,v)->log("SKIP   "+labels.getOrDefault(k,k)+" ["+k+"]  "+v));
                p.reused.forEach(k->log("PRESERVED   "+k+"   Identical verified active JAR"));
                p.files.forEach((k,f)->{if(!p.reused.contains(k))log("READY  "+labels.getOrDefault(k,"dependency")+"  "+f.name()+"  "+f.version());});
                log("\nPREVIEW   "+(p.files.size()-p.reused.size())+" ready   /   "+p.failed.size()+" skipped   /   "+p.mods);
                plan=p;approved=s;
            }catch(Exception ex){p.close();throw ex;}
        });
    }
    void hotbar(){
        try{
            Selection s=selection();
            Path hot=Target.prism().resolve("instances/hacks/minecraft/hotbar.nbt");
            if(!Files.isRegularFile(hot)){
                var fc=new JFileChooser();if(fc.showOpenDialog(this)!=0)return;hot=fc.getSelectedFile().toPath();
            }
            Path source=hot;
            if(yes("Import "+hot+" into "+s.target.root()+"?\n1.21.11 only. Existing hotbars remain active with a backup and separate candidate."))runTask(()->log(Installer.hotbar(source,s.target.root(),s.game)));
        }catch(Exception ex){error(ex);}
    }
    void discard(){if(plan!=null)try{plan.close();}catch(Exception ex){log(ex.toString());}plan=null;approved=null;install.setEnabled(false);}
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

                install.setEnabled(plan!=null&&plan.files.size()>plan.reused.size());status.setText("Finished    /    Review the report above");
            });}
        });
    }
    public static void main(String[] args){
        SwingUtilities.invokeLater(()->{
            try{
                UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
                var app=new ModOrbit();app.setVisible(true);
                if(args.length>0&&args[0].equals("--smoke")){if(args.length>1){
                    app.groups.get(0).doClick();app.groups.get(3).doClick();
                    var img=new java.awt.image.BufferedImage(app.getWidth(),app.getHeight(),1);
                    app.paint(img.createGraphics());javax.imageio.ImageIO.write(img,"png",new File(args[1]));
                }
                app.dispose();System.out.println("GUI initialized");}
            }catch(Exception e){e.printStackTrace();System.exit(1);}
        });
    }
}
