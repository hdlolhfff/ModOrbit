import java.awt.*;
import java.nio.file.*;
import java.io.IOException;
import javax.swing.*;

final class OptionsEditor {
    static void show(ModOrbit app,Target target)throws IOException{
        var file=GameOptions.open(GameOptions.destination(target));
        var text=new JTextArea(file.original(),22,72);
        text.setEditable(true);
        text.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));
        text.setCaretPosition(0);
        var panel=new JPanel(new BorderLayout(8,8));
        var info=new JPanel(new GridLayout(0,1));
        info.add(new JLabel(System.getProperty("os.name")+"    /    "+file.path()));
        boolean shared=target==null||target.hotbarRoot()==null;
        info.add(new JLabel(shared?"Shared settings affect every instance using this folder.":"Settings for the selected game folder."));
        info.add(new JLabel("Edit values only. Import previews selected same-version preferences. All other fields stay in place."));
        panel.add(info,BorderLayout.NORTH);
        panel.add(new JScrollPane(text),BorderLayout.CENTER);
        var search=new JTextField(24);
        var find=new JButton("Find next");
        find.addActionListener(e->{
            String key=search.getText();
            if(key.isBlank())return;
            String data=text.getText();
            int pos=data.indexOf(key,text.getSelectionEnd());
            if(pos<0)pos=data.indexOf(key);
            if(pos>=0){text.requestFocusInWindow();text.select(pos,pos+key.length());}
            else Toolkit.getDefaultToolkit().beep();
        });
        search.addActionListener(e->find.doClick());
        var tools=new JPanel(new FlowLayout(FlowLayout.LEFT));
        tools.add(search);tools.add(find);
        panel.add(tools,BorderLayout.SOUTH);
        Object[] choices={"Review changes","Import options…","Cancel"};
        while(true){
            int choice=JOptionPane.showOptionDialog(app,panel,"Minecraft options",JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE,null,choices,choices[2]);
            if(choice<0||choice==2)return;
            try{
                var change=file.merge(text.getText(),false);
                if(choice==1){
                    var chooser=new JFileChooser();
                    if(chooser.showOpenDialog(app)!=JFileChooser.APPROVE_OPTION)continue;
                    var imported=file.mergeInto(change.contents(),GameOptions.read(chooser.getSelectedFile().toPath()),true);
                    String omissions="Omitted "+imported.omitted()+" unsupported, invalid or source-only differences.";
                    if(imported.summary().isEmpty())JOptionPane.showMessageDialog(app,"No matching changes. "+omissions);
                    else{
                        Object[] buttons={"Load into editor","Cancel"};
                        if(JOptionPane.showOptionDialog(app,new Object[]{imported.summary(),omissions},
                            "Review import • no save yet",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,
                            null,buttons,buttons[1])==0){
                            text.setText(imported.contents());text.setCaretPosition(0);
                        }
                    }
                    continue;
                }
                if(change.summary().isEmpty()){JOptionPane.showMessageDialog(app,"No changes.");continue;}
                var diff=new JTextArea(change.summary(),14,68);
                diff.setEditable(false);diff.setCaretPosition(0);
                Object[] message={file.path().toString(),new JScrollPane(diff),
                    "Close Minecraft, OneClient and other editors. A private backup will be retained."};
                Object[] save={"Save with backup","Cancel"};
                if(JOptionPane.showOptionDialog(app,message,"Save Minecraft options?",JOptionPane.DEFAULT_OPTION,
                        JOptionPane.WARNING_MESSAGE,null,save,save[1])!=0)continue;
                Path backup=file.save(change,()->{
                    SettingsInventory.closed();
                    if(!file.path().equals(GameOptions.destination(target)))throw new IOException("Game directory changed");
                });
                app.log("Saved "+file.path()+"\nBackup "+backup);
                JOptionPane.showMessageDialog(app,"Saved. Backup retained at "+backup);
                return;
            }catch(IOException ex){app.error(ex);}
        }
    }
}
