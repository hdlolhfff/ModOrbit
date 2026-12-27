import java.util.*;
import java.util.regex.*;

// Track scalar spans, not reserialized objects. Preserve unknown fields, ordering,
// number spellings, line endings and identical repeated Minecraft options.
final class PreferenceDocument {
    record Span(int start,int end){}
    final Map<String,String> values=new LinkedHashMap<>();
    final Map<String,List<Span>> spans=new HashMap<>();
    final Set<String> duplicates=new HashSet<>();
    final Set<String> objects=new HashSet<>();
    final Map<String,Integer> emptyContainers=new LinkedHashMap<>();
    final String text;
    private int pos;
    private int nodes;
    private boolean keybindArrays;
    private PreferenceDocument(String text){this.text=text;}
    private static void require(boolean ok){
        if(!ok)throw new IllegalArgumentException("Malformed or ambiguous preference document");
    }
    private void field(String key,int start,int end){
        String raw=text.substring(start,end);
        String previous=values.putIfAbsent(key,raw);
        if(previous!=null){require(previous.equals(raw));duplicates.add(key);}
        spans.computeIfAbsent(key,k->new ArrayList<>()).add(new Span(start,end));
    }
    static PreferenceDocument options(String text){
        var d=new PreferenceDocument(text);
        require(text.indexOf('\0')<0 && !text.replace("\r\n","").contains("\r"));
        for(int i=0;i<text.length();){
            int newline=text.indexOf('\n',i);
            int end=newline<0?text.length():newline;
            if(end>i&&text.charAt(end-1)=='\r')end--;
            if(end>i){
                int colon=text.indexOf(':',i);
                require(colon>i&&colon<end&&++d.nodes<=20000);
                d.field(text.substring(i,colon),colon+1,end);
            }
            i=newline<0?text.length():newline+1;
        }
        return d;
    }
    static PreferenceDocument json(String text){
        return json(text,false);
    }
    static PreferenceDocument json(String text,boolean keybindArrays){
        var d=new PreferenceDocument(text);
        d.keybindArrays=keybindArrays;
        if(text.startsWith("\uFEFF"))d.pos++;
        require(d.peek()=='{');
        d.value("",0);
        d.space();
        require(d.pos==text.length());
        return d;
    }
    private void space(){while(pos<text.length()&&" \r\n\t".indexOf(text.charAt(pos))>=0)pos++;}
    private char peek(){space();require(pos<text.length());return text.charAt(pos);}
    private boolean take(char c){if(peek()!=c)return false;pos++;return true;}
    private static final Pattern NUMBER=Pattern.compile("true|false|null|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?");
    private String string(){
        int start=pos;
        require(take('"'));
        while(pos<text.length()){
            char c=text.charAt(pos++);
            require(c>=32);
            if(c=='"')return Json.parse(text.substring(start,pos)).toString();
            if(c=='\\'){
                require(pos<text.length());
                char escape=text.charAt(pos++);
                require("\"\\/bfnrtu".indexOf(escape)>=0);
                if(escape=='u'){
                    require(pos+4<=text.length()&&text.substring(pos,pos+4).matches("[a-fA-F0-9]{4}"));
                    pos+=4;
                }
            }
        }
        throw new IllegalArgumentException("Unterminated string");
    }
    private void value(String path,int depth){
        require(depth<=40&&++nodes<=60000&&path.length()<=2048);
        space();
        int offset=pos;
        if(take('{')){
            objects.add(path);
            var seen=new HashSet<String>();
            if(!take('}')){
                do{
                    space();
                    String key=string();
                    require(seen.add(key)&&take(':'));
                    value(path+"/"+key.replace("~","~0").replace("/","~1"),depth+1);
                }while(take(','));
                require(take('}'));
            }else emptyContainers.put(path,offset);
        }else if(keybindArrays&&peek()=='['&&
                path.matches("/(acceptDuoEmote|declineDuoEmote|ping)Keybind/(keyCodes|mouseBtns)")){
            int start=pos;
            require(take('['));
            if(!take(']')){
                do{
                    if(peek()=='"')string();
                    else{
                        Matcher m=NUMBER.matcher(text).region(pos,text.length());
                        require(m.lookingAt());
                        pos=m.end();
                    }
                }while(take(','));
                require(take(']'));
            }
            field(path,start,pos);
        }else if(take('[')){
            int i=0;
            if(!take(']')){
                do{value(path+"/"+i++,depth+1);}while(take(','));
                require(take(']'));
            }else emptyContainers.put(path,offset);
        }else{
            int start=pos;
            if(peek()=='"')string();
            else{
                Matcher m=NUMBER.matcher(text).region(pos,text.length());
                require(m.lookingAt());
                pos=m.end();
            }
            field(path,start,pos);
        }
    }
    // Only flat generated scalar files. Reject continuation lines, sections,
    // quoted keys and escapes instead of guessing at properties/TOML syntax.
    static PreferenceDocument flat(String text,boolean toml){
        var d=new PreferenceDocument(text);
        var line=Pattern.compile("[ \\t]*([a-zA-Z_][a-zA-Z_0-9.-]*)[ \\t]*=[ \\t]*([a-zA-Z_0-9.-]+)[ \\t]*"+(toml?"(?:#.*)?":""));
        for(int start=0;start<text.length();){
            int end=text.indexOf('\n',start);
            if(end<0)end=text.length();
            String s=text.substring(start,end);
            if(s.endsWith("\r"))s=s.substring(0,s.length()-1);
            require(s.indexOf('\r')<0&&s.indexOf('\0')<0);
            String trimmed=s.stripLeading();
            if(!trimmed.isBlank()&&!trimmed.startsWith("#")&&(toml||!trimmed.startsWith("!"))){
                Matcher m=line.matcher(s);
                require(m.matches()&&++d.nodes<=20000&&!d.values.containsKey(m.group(1)));
                d.field(m.group(1),start+m.start(2),start+m.end(2));
            }
            start=end+1;
        }
        return d;
    }
    String edit(Map<String,String> changes){
        var edits=new TreeMap<Integer,Map.Entry<Integer,String>>();
        changes.forEach((key,value)->{
            for(Span s:spans.get(key))edits.put(s.start,Map.entry(s.end,value));
        });
        var result=new StringBuilder();
        int from=0;
        for(var e:edits.entrySet()){
            result.append(text,from,e.getKey()).append(e.getValue().getValue());
            from=e.getValue().getKey();
        }
        return result.append(text,from,text.length()).toString();
    }
}
