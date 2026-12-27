import java.awt.*;
import javax.swing.*;
import javax.swing.plaf.basic.*;
import javax.swing.border.*;

class Theme {
    static final Color ink=new Color(15,18,20),card=new Color(29,33,36),edge=new Color(72,81,86),
        muted=new Color(166,180,185),text=new Color(239,244,245),accent=new Color(86,228,153);
    static final Font normal=new Font("SansSerif",Font.PLAIN,14),bold=normal.deriveFont(Font.BOLD);
    static final Border field=new CompoundBorder(new LineBorder(edge),new EmptyBorder(5,8,5,8));
    static void install(ModOrbit app){
        app.controls.setBackground(card);
        for(Component row:app.controls.getComponents()){
            row.setBackground(card);
            ((JPanel)row).setOpaque(true);
            for(Component c:((Container)row).getComponents()){
                if(c instanceof JLabel l){
                    if(l.getFont().getSize()<18){l.setForeground(text);l.setFont(normal);}
                }else if(c instanceof AbstractButton b){
                    boolean toggle=b instanceof JToggleButton;
                    b.setFont(bold);b.setOpaque(false);b.setRolloverEnabled(true);b.setContentAreaFilled(false);
                    b.setUI(new BasicButtonUI(){
                        public void paint(Graphics graphics,JComponent comp){
                            Graphics2D g=(Graphics2D)graphics.create();
                            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                            int w=b.getWidth(),h=b.getHeight();
                            boolean selected=toggle&&b.isSelected();
                            boolean action=b.isEnabled()&&(b==app.install||b==app.preview||b==app.applyUpdates);
                            g.setColor(selected||action?accent:b.getModel().isRollover()?edge:new Color(39,45,49));
                            g.fillRoundRect(1,1,w-2,h-2,12,12);
                            g.setColor(b.hasFocus()?text:selected||action?accent:edge);
                            g.drawRoundRect(1,1,w-3,h-3,12,12);
                            String s=(selected?"✓ ":"")+b.getText();
                            g.setColor(selected||action?ink:b.isEnabled()?text:muted);g.setFont(bold);
                            FontMetrics fm=g.getFontMetrics();
                            g.drawString(s,(w-fm.stringWidth(s))/2,(h-fm.getHeight())/2+fm.getAscent());
                            g.dispose();
                        }
                    });
                    b.setBorder(new EmptyBorder(8,toggle?19:14,8,toggle?19:14));
                }else if(c instanceof JTextField f){
                    f.setUI(new BasicTextFieldUI());f.setOpaque(true);f.setBorder(field);
                    f.setBackground(ink);f.setForeground(text);f.setDisabledTextColor(muted);f.setCaretColor(accent);f.setFont(normal);
                }else if(c instanceof JComboBox<?> box){
                    box.setUI(new BasicComboBoxUI(){
                        protected JButton createArrowButton(){return new BasicArrowButton(SwingConstants.SOUTH,card,edge,accent,card);}
                        protected ComboPopup createPopup(){
                            ComboPopup popup=super.createPopup();
                            ToolTipManager.sharedInstance().registerComponent(popup.getList());
                            return popup;
                        }
                        public void paintCurrentValueBackground(Graphics g,Rectangle r,boolean focus){g.setColor(ink);g.fillRect(r.x,r.y,r.width,r.height);}
                    });
                    box.setFont(normal);box.setOpaque(true);box.setForeground(text);box.setBackground(ink);
                    box.setBorder(new LineBorder(edge));
                    box.setRenderer(new DefaultListCellRenderer(){
                        { putClientProperty("html.disable",Boolean.TRUE); }
                        public Component getListCellRendererComponent(JList<?> list,Object v,int index,boolean selected,boolean focus){
                            super.getListCellRendererComponent(list,v,index,selected,focus);
                            setBorder(new EmptyBorder(4,7,4,7));setOpaque(true);
                            setBackground(selected?accent:ink);setForeground(selected?ink:text);
                            setToolTipText(null);
                            if(v instanceof Target t){
                                setToolTipText(t.root().toString()+(t.issue().isBlank()?"":" — "+t.issue()));
                                if(!selected&&!t.issue().isBlank())setForeground(muted);
                            }
                            if(v==null){setText(app.targetPrompt);setForeground(muted);}
                            return this;
                        }
                    });
                }
            }
        }
        app.loaders.setPreferredSize(new Dimension(90,30));
        app.status.setFont(bold);app.output.setFont(new Font("Monospaced",Font.PLAIN,14));
        app.output.setBackground(ink);app.output.setForeground(text);
        app.output.setSelectionColor(accent);app.output.setSelectedTextColor(ink);
        JScrollPane scroll=(JScrollPane)app.output.getParent().getParent();
        scroll.setBorder(new LineBorder(edge));scroll.getViewport().setBackground(ink);
        scroll.getVerticalScrollBar().setUI(new BasicScrollBarUI(){
            protected void configureScrollBarColors(){trackColor=ink;thumbColor=edge;}
            protected JButton createDecreaseButton(int o){return hidden();}
            protected JButton createIncreaseButton(int o){return hidden();}
            JButton hidden(){JButton b=new JButton();b.setPreferredSize(new Dimension(0,0));return b;}
        });
    }
}
