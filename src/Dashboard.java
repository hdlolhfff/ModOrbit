import java.awt.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.*;
import javax.swing.table.*;
import javax.swing.event.*;

final class Dashboard extends Theme {
    private final CardLayout views=new CardLayout();
    private final JPanel content=new JPanel(views);
    private final JToggleButton inventory=new JToggleButton("Inventory"),activity=new JToggleButton("Activity");
    private final List<JComponent> actions=new ArrayList<>();
    private final ModOrbit app;
    private final JToggleButton modsTab=new JToggleButton("Mods"),importsTab=new JToggleButton("Imports");
    private final CardLayout actionsView=new CardLayout();
    private final JPanel choices=panel(actionsView);
    private final JLabel loaderCaption=caption("Loader"),hint=caption(""),importHint=caption("");
    private final java.util.List<JButton> imports=new ArrayList<>();
    private final JButton tools=new JButton("Tools  ▾");
    private final JPopupMenu menu=new JPopupMenu();
    private final JTextField search=new JTextField(15){
        protected void paintComponent(Graphics g){
            super.paintComponent(g);
            if(getText().isEmpty()&&!hasFocus()){
                g.setColor(muted);
                var fm=g.getFontMetrics();
                g.drawString("Search inventory…",10,(getHeight()+fm.getAscent()-fm.getDescent())/2);
            }
        }
    };
    private final JLabel count=label("",muted,normal.deriveFont(12f));
    private static JPanel panel(LayoutManager layout){
        var panel=new JPanel(layout);panel.setOpaque(false);return panel;
    }
    private static JPanel row(Component... items){
        var row=panel(new GridLayout(1,items.length,8,0));
        for(var c:items)row.add(c);
        return row;
    }
    private static JLabel caption(String text){return label(text,muted,bold.deriveFont(12f));}
    private static void line(JPanel parent,JComponent child,int height,int gap){
        parent.add(Box.createVerticalStrut(gap));
        child.setAlignmentX(Component.LEFT_ALIGNMENT);
        child.setMaximumSize(new Dimension(Integer.MAX_VALUE,height));
        child.setPreferredSize(new Dimension(300,height));
        parent.add(child);
    }
    private void action(JButton button){
        Theme.button(button);actions.add(button);
    }
    Dashboard(ModOrbit app,JButton cancel)throws Exception{
        this.app=app;
        var root=new JPanel(new BorderLayout());
        root.setBackground(ink);app.setContentPane(root);
        var bar=panel(new BorderLayout());
        bar.setBorder(new CompoundBorder(new MatteBorder(0,0,1,0,edge),new EmptyBorder(10,16,10,16)));
        var brand=panel(new FlowLayout(FlowLayout.LEFT,8,0));
        brand.add(new JLabel(orbit()));brand.add(label("ModOrbit",text,bold.deriveFont(21f)));
        brand.add(label(Diagnostics.VERSION,accent,bold));
        bar.add(brand,BorderLayout.WEST);
        var utilities=panel(new FlowLayout(FlowLayout.RIGHT,8,0));
        JButton logs=new JButton("Open logs");
        button(logs);logs.addActionListener(e->{
            try{Desktop.getDesktop().open(Diagnostics.folder().toFile());}catch(Exception ex){app.error(ex);}
        });
        action(tools);utilities.add(logs);utilities.add(tools);
        bar.add(utilities,BorderLayout.EAST);root.add(bar,BorderLayout.NORTH);
        menu.setBackground(card);menu.setBorder(new CompoundBorder(new LineBorder(edge),new EmptyBorder(5,5,5,5)));
        var preset=new JMenuItem("Apply personal preset…");
        preset.addActionListener(e->PresetDialog.show(app));
        var copy=new JMenuItem("Copy settings & FPS…");
        copy.addActionListener(e->SettingsDialog.show(app));
        for(var item:List.of(app.options,preset,copy,app.bars,app.reviewManaged)){
            if(item==app.reviewManaged)menu.addSeparator();
            item.setBackground(card);item.setForeground(text);item.setFont(normal);
            item.setBorder(new EmptyBorder(9,12,9,12));menu.add(item);
        }
        tools.addActionListener(e->menu.show(tools,tools.getWidth()-menu.getPreferredSize().width,tools.getHeight()+5));

        var side=new JPanel();
        side.setLayout(new BoxLayout(side,BoxLayout.Y_AXIS));
        side.setBackground(card);side.setBorder(new EmptyBorder(18,20,20,20));
        side.setPreferredSize(new Dimension(352,540));
        line(side,label("Instance",text,bold.deriveFont(17f)),24,0);
        combo(app);actions.add(app.targets);line(side,app.targets,37,10);
        action(app.browse);action(app.refresh);
        line(side,row(app.browse,app.refresh),34,8);
        line(side,row(caption("Minecraft"),loaderCaption,caption("Game Java")),18,18);
        for(var f:List.of(app.game,app.build,app.runtime,app.destination)){
            field(f);actions.add(f);f.setFont(normal.deriveFont(13f));f.setColumns(0);
        }
        line(side,row(app.game,app.build,app.runtime),33,4);
        line(side,caption("Mods folder"),18,12);
        app.destination.setEditable(false);app.destination.setForeground(muted);
        line(side,app.destination,33,4);
        var rule=new JSeparator();rule.setForeground(edge);rule.setBackground(edge);
        line(side,rule,1,20);
        var sections=new ButtonGroup();
        for(var tab:List.of(modsTab,importsTab)){
            button(tab);actions.add(tab);sections.add(tab);
            tab.addActionListener(e->{
                actionsView.show(choices,tab==modsTab?"mods":"imports");
                app.updateTargetActions();
            });
        }
        line(side,row(modsTab,importsTab),34,14);
        var modPanel=panel(null);
        modPanel.setLayout(new BoxLayout(modPanel,BoxLayout.Y_AXIS));
        var categories=panel(new GridLayout(1,4,6,0));
        for(String name:List.of("FPS","PvP","QoL","All")){
            var b=new JToggleButton(name);app.groups.add(b);button(b);
            actions.add(b);categories.add(b);
            b.setToolTipText(switch(name){
                case "FPS"->"Performance";case "PvP"->"Player combat";case "QoL"->"Quality of life";
                default->"Include all three categories";
            });
            b.addItemListener(e->{
                if(b.isSelected())for(var other:app.groups)
                    if(other!=b&&(name.equals("All")||other.getText().equals("All")))other.setSelected(false);
                app.inputsChanged();
            });
        }
        line(modPanel,categories,36,10);
        line(modPanel,hint,20,7);
        action(app.preview);action(app.install);action(app.checkUpdates);
        app.install.setEnabled(false);
        var primary=panel(new BorderLayout(8,0));primary.add(app.preview);primary.add(app.install,BorderLayout.EAST);
        line(modPanel,primary,41,14);
        modPanel.add(Box.createVerticalGlue());
        choices.add(modPanel,"mods");
        var files=panel(null);
        files.setLayout(new BoxLayout(files,BoxLayout.Y_AXIS));
        for(var mode:PackPreset.Mode.values()){
            var button=new JButton(mode.label);
            action(button);imports.add(button);
            button.putClientProperty("primary",mode==PackPreset.Mode.BOTH);
            button.addActionListener(e->app.importPack(mode));
            line(files,button,34,6);
        }
        line(files,importHint,18,6);
        choices.add(files,"imports");
        line(side,choices,146,4);
        side.add(Box.createVerticalGlue());
        line(side,app.checkUpdates,36,18);
        root.add(side,BorderLayout.WEST);

        var main=panel(new BorderLayout(0,14));main.setBorder(new EmptyBorder(18,20,14,20));
        var top=panel(new BorderLayout(12,0));
        var tabs=new ButtonGroup();
        for(var tab:List.of(inventory,activity)){button(tab);tabs.add(tab);}
        inventory.addActionListener(e->inventory());activity.addActionListener(e->activity());
        top.add(row(inventory,activity),BorderLayout.WEST);
        var filter=panel(new BorderLayout(10,0));
        field(search);search.getAccessibleContext().setAccessibleName("Search inventory");
        search.setToolTipText("Search by mod, category or version");
        filter.add(count,BorderLayout.WEST);filter.add(search);
        top.add(filter,BorderLayout.EAST);
        main.add(top,BorderLayout.NORTH);
        app.output.setEditable(false);app.output.setLineWrap(false);
        app.output.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));app.output.setMargin(new Insets(9,4,10,8));
        app.output.setBackground(ink);app.output.setForeground(text);
        app.output.setSelectionColor(accent);app.output.setSelectedTextColor(ink);
        content.add(table(),"catalog");content.add(scroll(app.output),"activity");
        main.add(content);root.add(main);
        var footer=panel(new BorderLayout(12,0));
        footer.setBorder(new CompoundBorder(new MatteBorder(1,0,0,0,edge),new EmptyBorder(8,20,8,20)));
        footer.setPreferredSize(new Dimension(0,54));
        app.status.setFont(bold);app.status.setForeground(accent);
        footer.add(app.status);button(cancel);footer.add(cancel,BorderLayout.EAST);root.add(footer,BorderLayout.SOUTH);
        inventory();
    }
    boolean importing(){return importsTab.isSelected();}
    void selected(Target target){
        boolean pack=target!=null&&target.nonFabric();
        loaderCaption.setText(target==null?"Loader":target.loaderLabel());
        hint.setText(pack||target!=null&&target.oneClientData()==null?"Mods only • Settings are in Imports":"Includes settings and compatible hotbar");
        importHint.setText(target!=null&&PortablePreset.hasBar(target.game())?
            "Built-in settings and hotbar • "+target.game():"No bundled hotbar for this version");
        (pack?importsTab:modsTab).setSelected(true);
        actionsView.show(choices,pack?"imports":"mods");
        app.checkUpdates.setVisible(!pack&&target!=null&&target.oneClientData()!=null);
    }
    void availability(Target t){
        boolean ready=t!=null&&t.issue().isEmpty()&&PresetVersions.id(t.game())>0;
        imports.forEach(b->b.setEnabled(ready));
        importsTab.setEnabled(ready);
        modsTab.setEnabled(t==null||!t.nonFabric()||t.canInstall());
        modsTab.setToolTipText(t==null?null:t.installIssue());
    }
    void activity(){show(false);}
    void inventory(){show(true);}
    private void show(boolean catalog){
        views.show(content,catalog?"catalog":"activity");
        (catalog?inventory:activity).setSelected(true);
        search.setVisible(catalog);count.setVisible(catalog);
    }
    void busy(boolean busy){
        if(busy){menu.setVisible(false);activity();}
        actions.forEach(c->c.setEnabled(!busy));
    }
    private JComponent table()throws Exception{
        var model=new DefaultTableModel(new String[]{"Mod","Category","Catalog version"},0){
            public boolean isCellEditable(int r,int c){return false;}
        };
        for(Json mod:Resolver.inventory())model.addRow(new Object[]{mod.str("name"),mod.str("category"),mod.str("version")});
        var table=new JTable(model);
        table.setRowHeight(35);table.setShowGrid(false);table.setBackground(ink);table.setForeground(text);
        table.setFont(normal);table.setSelectionBackground(selected);table.setSelectionForeground(text);
        table.setFillsViewportHeight(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(260);
        table.getColumnModel().getColumn(1).setPreferredWidth(96);
        table.getColumnModel().getColumn(2).setPreferredWidth(185);
        var header=table.getTableHeader();
        header.setReorderingAllowed(false);header.setBackground(surface);header.setForeground(muted);header.setFont(bold);
        header.setPreferredSize(new Dimension(0,34));
        header.setDefaultRenderer(new DefaultTableCellRenderer(){
            public Component getTableCellRendererComponent(JTable t,Object value,boolean sel,boolean focus,int r,int c){
                super.getTableCellRendererComponent(t,value,sel,focus,r,c);
                var keys=t.getRowSorter().getSortKeys();
                if(!keys.isEmpty()&&keys.getFirst().getColumn()==c)
                    setText(value+(keys.getFirst().getSortOrder()==SortOrder.ASCENDING?"  ↑":"  ↓"));
                setBackground(surface);setForeground(muted);setFont(bold.deriveFont(12f));
                setBorder(new EmptyBorder(0,12,0,8));
                return this;
            }
        });
        table.setDefaultRenderer(Object.class,new DefaultTableCellRenderer(){
            {putClientProperty("html.disable",Boolean.TRUE);}
            public Component getTableCellRendererComponent(JTable t,Object value,boolean sel,boolean focus,int r,int c){
                super.getTableCellRendererComponent(t,value,sel,focus,r,c);
                setBorder(new EmptyBorder(0,12,0,8));
                setBackground(sel?selected:r%2==0?ink:card);
                setForeground(c==1?accent:c==2?muted:text);
                setFont(c==1?bold.deriveFont(12f):normal.deriveFont(13f));
                setToolTipText(String.valueOf(value));return this;
            }
        });
        var sorter=new TableRowSorter<>(model);table.setRowSorter(sorter);sorter.toggleSortOrder(0);
        search.getDocument().addDocumentListener(new DocumentListener(){
            public void insertUpdate(DocumentEvent e){filter();}
            public void removeUpdate(DocumentEvent e){filter();}
            public void changedUpdate(DocumentEvent e){filter();}
            void filter(){
                String q=search.getText().strip();
                sorter.setRowFilter(q.isEmpty()?null:RowFilter.regexFilter("(?iu)"+java.util.regex.Pattern.quote(q)));
                count.setText(table.getRowCount()+" mods");
            }
        });
        count.setText(table.getRowCount()+" mods");
        var pane=scroll(table);
        var corner=new JPanel();corner.setBackground(surface);
        pane.setCorner(JScrollPane.UPPER_RIGHT_CORNER,corner);
        return pane;
    }
}
