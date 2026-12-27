import java.awt.*;
import java.awt.geom.*;
import javax.swing.*;
import javax.swing.plaf.basic.*;
import javax.swing.border.*;

class Theme {
    static final Color ink=new Color(16,20,24),card=new Color(24,30,35),edge=new Color(53,64,72),
        muted=new Color(159,175,186),text=new Color(234,241,244),accent=new Color(95,229,171),
        surface=new Color(34,42,49),selected=new Color(25,63,53);
    static final Font normal=new Font("SansSerif",Font.PLAIN,14),bold=normal.deriveFont(Font.BOLD);
    static JLabel label(String title,Color color,Font font){
        var l=new JLabel(title);l.setForeground(color);l.setFont(font);return l;
    }
    static void button(AbstractButton b){
        b.setFont(bold);b.setOpaque(false);b.setRolloverEnabled(true);b.setContentAreaFilled(false);
        b.setUI(new BasicButtonUI(){
            public void paint(Graphics graphics,JComponent comp){
                var g=(Graphics2D)graphics.create();
                try{
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                    boolean on=b.isSelected(),hot=b.isEnabled()&&b.getModel().isRollover();
                    boolean primary=b.isEnabled()&&Boolean.TRUE.equals(b.getClientProperty("primary"));
                    int w=b.getWidth(),h=b.getHeight();
                    g.setColor(primary?(hot?accent.brighter():accent):on?selected:hot?edge:surface);
                    g.fillRoundRect(0,0,w,h,15,15);
                    g.setColor(b.hasFocus()?text:on||primary?accent:edge);
                    g.drawRoundRect(0,0,w-1,h-1,15,15);
                    g.setColor(!b.isEnabled()?muted:primary?ink:on?accent:text);
                    g.setFont(b.getFont());
                    var fm=g.getFontMetrics();
                    g.drawString(b.getText(),(w-fm.stringWidth(b.getText()))/2,(h-fm.getHeight())/2+fm.getAscent()+(b.getModel().isPressed()?1:0));
                }finally{g.dispose();}
            }
        });
        b.setBorder(new EmptyBorder(9,14,9,14));
    }
    static void field(JTextField f){
        f.setUI(new BasicTextFieldUI());f.setOpaque(true);
        f.setBorder(new CompoundBorder(new LineBorder(edge),new EmptyBorder(6,8,6,8)));
        f.setBackground(ink);f.setForeground(text);f.setDisabledTextColor(muted);f.setCaretColor(accent);
        f.setSelectionColor(accent);f.setSelectedTextColor(ink);f.setFont(normal);
    }
    static void combo(ModOrbit app){
        var box=app.targets;
        box.setUI(new BasicComboBoxUI(){
            protected JButton createArrowButton(){
                var arrow=new BasicArrowButton(SwingConstants.SOUTH,surface,surface,accent,surface);
                arrow.setBorderPainted(false);return arrow;
            }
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
            {putClientProperty("html.disable",Boolean.TRUE);}
            public Component getListCellRendererComponent(JList<?> list,Object v,int index,boolean active,boolean focus){
                super.getListCellRendererComponent(list,v,index,active,focus);
                setBorder(new EmptyBorder(6,9,6,9));setOpaque(true);
                setBackground(active?selected:ink);setForeground(active?accent:text);setToolTipText(null);
                if(v instanceof Target t){
                    setToolTipText(t.root().toString()+(t.issue().isBlank()?"":" — "+t.issue()));
                    if(!active&&!t.issue().isBlank())setForeground(muted);
                }
                if(v==null){setText(app.targetPrompt);setForeground(muted);}
                return this;
            }
        });
    }
    static JScrollPane scroll(JComponent content){
        var scroll=new JScrollPane(content);scroll.setBorder(null);scroll.setViewportBorder(null);
        scroll.setBackground(ink);scroll.getViewport().setBackground(ink);
        for(var bar:new JScrollBar[]{scroll.getVerticalScrollBar(),scroll.getHorizontalScrollBar()}){
            bar.setUI(new BasicScrollBarUI(){
                protected void configureScrollBarColors(){trackColor=ink;thumbColor=edge;}
                protected JButton createDecreaseButton(int o){return hidden();}
                protected JButton createIncreaseButton(int o){return hidden();}
                JButton hidden(){JButton b=new JButton();b.setPreferredSize(new Dimension(0,0));return b;}
            });
        }
        return scroll;
    }
    static Icon orbit(){
        return new Icon(){
            public int getIconWidth(){return 38;}
            public int getIconHeight(){return 38;}
            public void paintIcon(Component c,Graphics graphics,int x,int y){
                var g=(Graphics2D)graphics.create();
                g.translate(x+19,y+19);g.rotate(-.56);g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(accent);g.setStroke(new BasicStroke(2f));
                g.draw(new Ellipse2D.Double(-18,-8,36,16));g.fillOval(-6,-6,12,12);
                g.setColor(text);g.fillOval(8,-9,6,6);g.dispose();
            }
        };
    }
}
