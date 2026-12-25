import java.awt.*;
import java.nio.file.*;
import java.io.IOException;
import javax.swing.*;

final class OptionsEditor {
    static void show(ModOrbit app,Target target)throws IOException{
        var file=GameOptions.open(GameOptions.destination(target));
        var text=new JTextArea(file.original(),22,72);
        text.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));
        text.setCaretPosition(0);
        var panel=new JPanel(new BorderLayout(8,8));
        var info=new JPanel(new GridLayout(0,1));
        info.add(new JLabel(System.getProperty("os.name")+"    /    "+file.path()));
        boolean shared=target==null||target.hotbarRoot()==null;
        info.add(new JLabel(shared?"Shared settings affect every instance using this folder.":"Settings for the selected game folder."));
        info.add(new JLabel("Edit values after the first colon. Import merges matching settings and keeps device preferences."));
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
        Object[] buttons={"Review changes","Import options…","Cancel"};
        while(true){
            int choice=JOptionPane.showOptionDialog(app,panel,"Minecraft options",JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE,null,buttons,buttons[0]);
            if(choice<0||choice==2)return;
            try{
                var change=file.merge(text.getText(),false);
                if(choice==1){
                    var chooser=new JFileChooser();
                    if(chooser.showOpenDialog(app)!=JFileChooser.APPROVE_OPTION)continue;
                    var pending=new GameOptions(file.path(),change.contents());
                    var imported=pending.merge(GameOptions.read(chooser.getSelectedFile().toPath()),true);
                    if(imported.summary().isEmpty())JOptionPane.showMessageDialog(app,"No matching settings changed.");
                    else{text.setText(imported.contents());text.setCaretPosition(0);}
                    continue;
                }
                if(change.summary().isEmpty()){JOptionPane.showMessageDialog(app,"No changes to save.");continue;}
                var diff=new JTextArea(change.summary(),14,68);
                diff.setEditable(false);diff.setCaretPosition(0);
                Object[] review={file.path().toString(),new JScrollPane(diff),
                    "Close Minecraft before saving. A backup will be kept beside options.txt."};
                if(JOptionPane.showConfirmDialog(app,review,"Save Minecraft settings?",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)continue;
                if(!file.path().equals(GameOptions.destination(target)))throw new IOException("Game folder changed. Reopen the editor.");
                Path backup=file.save(change);
                app.log("Saved "+file.path()+"\nBackup "+backup);
                return;
            }catch(IOException ex){app.error(ex);}
        }
    }
}
