import java.awt.*;
import java.io.IOException;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.*;

final class PresetDialog {
    private PresetDialog(){}
    private static final String ALL="All sections";
    private static final class Grid extends AbstractTableModel {
        final PresetReview review;
        final Set<Integer> selected=new HashSet<>();
        final String[] names;
        Grid(PresetReview review){
            this.review=review;
            names=review==null?new String[]{"Section","Setting","Screenshot","Editor support"}:
                new String[]{"Use","Instance","Section","Setting","Screenshot","Current","Proposed","Status"};
        }
        public String getColumnName(int col){return names[col];}
        public int getColumnCount(){return names.length;}
        public int getRowCount(){return review==null?PersonalPreset.ITEMS.size():review.rows.size();}
        public Class<?> getColumnClass(int c){return review!=null&&c==0?Boolean.class:String.class;}
        public boolean isCellEditable(int row,int col){
            return review!=null&&col==0&&review.rows.get(row).state()==PresetReview.State.CHANGE;
        }
        public void setValueAt(Object v,int row,int col){
            if(!isCellEditable(row,col))return;
            if(Boolean.TRUE.equals(v))selected.add(row);else selected.remove(row);
            fireTableCellUpdated(row,col);
        }
        PersonalPreset.Item item(int row){
            return review==null?PersonalPreset.ITEMS.get(row):review.rows.get(row).item();
        }
        public Object getValueAt(int row,int col){
            var item=item(row);
            if(review==null)return switch(col){
                case 0->item.page();case 1->item.setting();case 2->item.shown();
                default->item.key().isEmpty()?"View only · "+item.note():item.note();
            };
            var line=review.rows.get(row);
            return switch(col){
                case 0->selected.contains(row);case 1->line.label();case 2->item.page();
                case 3->item.setting();case 4->item.shown();case 5->line.current();
                case 6->line.proposal();default->line.state().label;
            };
        }
    }
    private static final class View extends JPanel {
        final Grid model;
        final JTable table;
        final TableRowSorter<Grid> sorter;
        final JTextField search=new JTextField(18);
        final JComboBox<String> sections=new JComboBox<>();
        final JCheckBox changes=new JCheckBox("Available changes only",true);
        final JLabel count=new JLabel(),detail=new JLabel(" ");
        View(PresetReview review){
            super(new BorderLayout(0,7));
            model=new Grid(review);
            table=new JTable(model){
                public Component prepareRenderer(TableCellRenderer renderer,int r,int c){
                    var comp=super.prepareRenderer(renderer,r,c);
                    int row=convertRowIndexToModel(r);
                    if(!isRowSelected(r)){
                        comp.setBackground(r%2==0?Theme.ink:Theme.card);
                        comp.setForeground(review==null||model.isCellEditable(row,0)?Theme.text:Theme.muted);
                        if(review!=null&&convertColumnIndexToModel(c)==6&&model.isCellEditable(row,0))
                            comp.setForeground(Theme.accent);
                    }
                    if(comp instanceof JCheckBox box)box.setEnabled(model.isCellEditable(row,0));
                    if(comp instanceof JLabel label)label.setBorder(new EmptyBorder(0,7,0,5));
                    return comp;
                }
                public String getToolTipText(java.awt.event.MouseEvent event){
                    int r=rowAtPoint(event.getPoint());
                    return r<0?null:describe(convertRowIndexToModel(r));
                }
            };
            table.setFont(Theme.normal);
            table.setRowHeight(31);table.setShowGrid(false);table.setIntercellSpacing(new Dimension());
            table.setBackground(Theme.ink);table.setForeground(Theme.text);
            table.setSelectionBackground(Theme.accent);table.setSelectionForeground(Theme.ink);
            table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            table.getTableHeader().setReorderingAllowed(false);
            table.getTableHeader().setFont(Theme.bold);
            table.getAccessibleContext().setAccessibleName("Personal settings");
            table.setFillsViewportHeight(true);
            int[] widths=review==null?new int[]{176,321,156,250}:new int[]{44,106,150,225,112,78,86,126};
            for(int i=0;i<widths.length;i++)table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            sorter=new TableRowSorter<>(model);
            table.setRowSorter(sorter);
            var area=new JScrollPane(table);
            Dimension screen=GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().getSize();
            int w=Math.max(620,Math.min(screen.width-145,review==null?930:1040));
            int h=Math.max(140,Math.min(screen.height-(review==null?475:375),review==null?335:440));
            area.setPreferredSize(new Dimension(w,h));
            add(area,BorderLayout.CENTER);
            sections.addItem(ALL);
            for(int i=0;i<model.getRowCount();i++){
                String name=model.item(i).page();
                if(i==0||!name.equals(model.item(i-1).page())){
                    if(((DefaultComboBoxModel<String>)sections.getModel()).getIndexOf(name)<0)sections.addItem(name);
                }
            }
            var filters=new JPanel(new FlowLayout(FlowLayout.LEFT,6,0));
            var label=new JLabel("Find");label.setLabelFor(search);
            filters.add(label);filters.add(search);filters.add(sections);
            sections.getAccessibleContext().setAccessibleName("Settings section");
            if(review!=null){
                changes.setSelected(review.rows.stream().anyMatch(r->r.state()==PresetReview.State.CHANGE));
                filters.add(changes);
            }
            add(filters,BorderLayout.NORTH);
            var bottom=new JPanel(new BorderLayout(0,4));
            detail.setPreferredSize(new Dimension(w,21));
            bottom.add(detail,BorderLayout.NORTH);bottom.add(count,BorderLayout.WEST);
            if(review!=null){
                var strip=new JPanel(new FlowLayout(FlowLayout.RIGHT,5,0));
                var select=new JButton("Select visible changes");
                var clear=new JButton("Clear all");
                select.addActionListener(e->{
                    finishEditing();
                    for(int i=0;i<table.getRowCount();i++){
                        int row=table.convertRowIndexToModel(i);
                        if(model.isCellEditable(row,0))model.selected.add(row);
                    }
                    table.repaint();refreshCount();
                });
                clear.addActionListener(e->{finishEditing();model.selected.clear();table.repaint();refreshCount();});
                strip.add(select);strip.add(clear);bottom.add(strip,BorderLayout.EAST);
            }
            add(bottom,BorderLayout.SOUTH);
            table.getSelectionModel().addListSelectionListener(e->{
                int r=table.getSelectedRow();
                detail.setText(r<0?" ":describe(table.convertRowIndexToModel(r)));
            });
            model.addTableModelListener(e->refreshCount());
            sections.addActionListener(e->filter());changes.addActionListener(e->filter());
            search.getDocument().addDocumentListener(new DocumentListener(){
                public void insertUpdate(DocumentEvent e){filter();}
                public void removeUpdate(DocumentEvent e){filter();}
                public void changedUpdate(DocumentEvent e){filter();}
            });
            filter();
        }
        void finishEditing(){if(table.isEditing())table.getCellEditor().stopCellEditing();}
        String describe(int row){
            var i=model.item(row);
            return i.setting()+"   ·   "+i.shown()+"   ·   "+
                (i.key().isEmpty()?i.note():model.review==null?i.key()+"   ·   "+i.note():model.review.rows.get(row).location());
        }
        void refreshCount(){
            int visible=table.getRowCount();
            count.setText(visible+" of "+model.getRowCount()+" rows"+
                (model.review==null?"":"   ·   "+model.selected.size()+" selected across all sections"));
        }
        void filter(){
            finishEditing();
            table.clearSelection();
            String term=search.getText().strip().toLowerCase(Locale.ROOT);
            String section=(String)sections.getSelectedItem();
            sorter.setRowFilter(new RowFilter<Grid,Integer>(){
                public boolean include(Entry<? extends Grid,? extends Integer> e){
                    int r=e.getIdentifier();
                    if(model.review!=null&&changes.isSelected()&&!model.isCellEditable(r,0))return false;
                    if(!ALL.equals(section)&&!model.item(r).page().equals(section))return false;
                    if(describe(r).toLowerCase(Locale.ROOT).contains(term))return true;
                    for(int c=1;c<model.getColumnCount();c++)
                        if(e.getStringValue(c).toLowerCase(Locale.ROOT).contains(term))return true;
                    return model.item(r).page().toLowerCase(Locale.ROOT).contains(term);
                }
            });
            refreshCount();
        }
    }
    static void show(ModOrbit app){
        var view=new View(null);
        var checks=new LinkedHashMap<JCheckBox,Target>();
        var list=new JPanel();
        list.setLayout(new BoxLayout(list,BoxLayout.Y_AXIS));
        for(int i=0;i<app.targets.getItemCount();i++){
            Target t=app.targets.getItemAt(i);
            try{SettingsIdentity.eligible(t);}catch(IOException unavailable){continue;}
            if(!PresetVersions.destination(t))continue;
            var box=new JCheckBox(t.game()+"   #"+t.clusterId()+"   "+SettingsIdentity.display(t.name()));
            box.setToolTipText(SettingsIdentity.display(t.root().toString()));
            checks.put(box,t);list.add(box);
        }
        var head=new JLabel("Personal settings   /   Fabric 1.16 – 26.4.1");
        head.setFont(Theme.bold.deriveFont(20f));
        String defaults="Unshown settings use defaults. They stay untouched here, including any custom values already in the destination.";
        String hint="Damage Tilt uses the later 20% image. The faded video switches are treated as on.";
        if(checks.isEmpty()){
            JOptionPane.showMessageDialog(app,new Object[]{head,defaults,hint,view,
                "To preview edits, load a ready, dedicated Fabric instance from 1.16 through 26.4.1 with Refresh or Browse."},
                "Screenshot reference",JOptionPane.PLAIN_MESSAGE);
            return;
        }
        var scroll=new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(600,Math.min(90,checks.size()*30+8)));
        var actions=new JPanel(new FlowLayout(FlowLayout.LEFT,6,0));
        var select=new JButton("Select all instances");
        var clear=new JButton("Clear");
        select.addActionListener(e->checks.keySet().forEach(box->box.setSelected(true)));
        clear.addActionListener(e->checks.keySet().forEach(box->box.setSelected(false)));
        actions.add(select);actions.add(clear);
        actions.add(new JLabel("Choose dedicated destinations. Close Minecraft and leave OneClient idle."));
        Object[] message={head,defaults,hint,view,actions,scroll};
        Object[] buttons={"Preview settings…","Close"};
        while(JOptionPane.showOptionDialog(app,message,"Personal settings",JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE,null,buttons,buttons[1])==0){
            var targets=checks.entrySet().stream().filter(e->e.getKey().isSelected()).map(Map.Entry::getValue).toList();
            if(targets.isEmpty()){
                JOptionPane.showMessageDialog(app,"Choose at least one destination to preview.");
                continue;
            }
            app.discard();
            app.runTask(()->{
                var review=PresetReview.open(targets);
                var choice=new AtomicReference<Set<Integer>>(Set.of());
                SwingUtilities.invokeAndWait(()->choice.set(confirm(app,review)));
                if(choice.get().isEmpty()){app.log("Preset closed. Nothing saved.");return;}
                var result=review.save(choice.get());
                for(int i=0;i<result.changed().size();i++)
                    app.log("Saved preset   "+result.changed().get(i)+"\nVerified backup   "+result.backups().get(i));
            });
            return;
        }
    }
    private static Set<Integer> confirm(ModOrbit app,PresetReview review){
        if(!review.notices.isEmpty()){
            var notes=new JTextArea(String.join("\n\n",review.notices),Math.min(14,review.notices.size()*3+1),68);
            notes.setLineWrap(true);notes.setWrapStyleWord(true);notes.setEditable(false);notes.setCaretPosition(0);
            JOptionPane.showMessageDialog(app,new JScrollPane(notes),"Some settings are unavailable",JOptionPane.WARNING_MESSAGE);
            if(review.rows.isEmpty())return Set.of();
        }
        var view=new View(review);
        var info="Only checked settings can change. Uncheck “Available changes only” to see matches and skips. Untested build.";
        if(review.rows.stream().noneMatch(r->r.state()==PresetReview.State.CHANGE)){
            JOptionPane.showMessageDialog(app,new Object[]{"No available changes. Matching and unavailable rows are shown.",view},
                "Personal settings",JOptionPane.PLAIN_MESSAGE);
            return Set.of();
        }
        Object[] buttons={"Review selected…","Cancel"};
        while(JOptionPane.showOptionDialog(app,new Object[]{info,view},"Choose settings",JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE,null,buttons,buttons[1])==0){
            view.finishEditing();
            var selected=Set.copyOf(view.model.selected);
            if(selected.isEmpty()){
                JOptionPane.showMessageDialog(app,"Check one or more available settings.");
                continue;
            }
            String summary;
            try{summary=review.summary(selected);}
            catch(IOException error){app.error(error);return Set.of();}
            var text=new JTextArea(summary,18,74);
            text.setLineWrap(true);text.setWrapStyleWord(true);text.setEditable(false);text.setCaretPosition(0);
            var agree=new JCheckBox("I reviewed the values and folders. Minecraft and other settings editors are closed.");
            Object[] details={new JScrollPane(text),
                "Review online visibility, link handling, input and graphics preferences before saving.",
                "Each file gets a private backup. An interruption can leave only some files changed.",agree};
            Object[] save={"Save with backups","Back","Cancel"};
            int response=JOptionPane.showOptionDialog(app,details,"Confirm "+selected.size()+" changes",
                JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,save,save[2]);
            if(response==0&&agree.isSelected())return selected;
            if(response==0)JOptionPane.showMessageDialog(app,"Confirm the review before saving. Nothing has been saved.");
            if(response<0||response==2)return Set.of();
        }
        return Set.of();
    }
}
