import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

record Json(Object value) {
    private enum Keys { LAST_WINS, UNIQUE, FABRIC }
    static Json parse(String s) {
        return parse(s,false);
    }
    static Json parse(String s,boolean uniqueKeys) {
        return parse(s,uniqueKeys?Keys.UNIQUE:Keys.LAST_WINS);
    }
    static Json fabricManifest(String s) {
        return parse(s,Keys.FABRIC);
    }
    private static Json parse(String s,Keys keys) {
        var p=new Parser(s.startsWith("\uFEFF")?s.substring(1):s,keys);
        Json j=p.read(0);
        if(p.pos<p.s.length() && !p.s.substring(p.pos).isBlank()) throw new IllegalArgumentException("Trailing JSON");
        return j;
    }
    Json get(String k){return new Json(value instanceof Map<?,?> m?m.get(k):null);}
    String str(String k){return get(k).toString();}
    public String toString(){return value==null?"":value.toString();}
    List<Json> list(){return value instanceof List<?> l?l.stream().map(Json::new).toList():List.of();}
    boolean has(String s){return value instanceof List<?> items&&items.contains(s);}
    Set<String> keys(){return value instanceof Map<?,?> m?new HashSet<>(m.keySet().stream().map(Object::toString).toList()):new HashSet<>();}
    // Preserve the distinction between quoted identity fields and bare JSON scalars.
    private record Scalar(String token){
        @Override public String toString(){return token;}
    }
    private static class Parser {
        private static final java.util.regex.Pattern SCALAR=java.util.regex.Pattern.compile("null|true|false|-?[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?");
        final String s;
        final Keys keys;
        int pos;
        Parser(String s,Keys keys){this.s=s;this.keys=keys;}
        private IllegalArgumentException duplicate(String key){
            if(keys!=Keys.FABRIC)return new IllegalArgumentException("Duplicate JSON key");
            String field=key.isEmpty()?"empty key":key.matches("[A-Za-z0-9_.-]{1,80}")?"‘"+key+"’":"key";
            return new IllegalArgumentException("Duplicate "+field+" in fabric.mod.json");
        }
        // TheCSDev's buildsc.resources.gradle generates two adjacent blocks,
        // each surrounded by empty-string fields. Match the complete sequence
        // in the root object only. Never merge or replace a named field.
        private static final List<String> GENERATED=List.of("","mixins","","","jars","");
        private void removeMarkers(List<String> fields,Map<String,Object> values){
            int start=fields.indexOf(""),end=fields.lastIndexOf("");
            if(start==end)return;
            if(end-start+1!=GENERATED.size()||!fields.subList(start,end+1).equals(GENERATED)||
               !new Scalar("1").equals(values.get("schemaVersion"))||
               !(values.get("mixins") instanceof List)||!(values.get("jars") instanceof List))
                throw duplicate("");
            values.remove("");
        }
        char peek(){while(Character.isWhitespace(s.charAt(pos)))pos++;return s.charAt(pos);}
        boolean take(char c){if(peek()!=c)return false;pos++;return true;}
        String string(){
            if(!take('"'))throw new IllegalArgumentException("Expected string");
            int start=pos;
            StringBuilder b=null;
            while(true){
                char c=s.charAt(pos++);
                if(c=='"')return b==null?s.substring(start,pos-1):b.toString();
                if(c=='\\'){
                    if(b==null)b=new StringBuilder().append(s,start,pos-1);
                    c=s.charAt(pos++);
                    if(c=='u'){c=(char)Integer.parseInt(s.substring(pos,pos+4),16);pos+=4;}
                    else c="\"\\/\b\f\n\r\t".charAt("\"\\/bfnrt".indexOf(c));
                }
                if(b!=null)b.append(c);
            }
        }
        Json read(int depth){
            if(depth>100)throw new IllegalArgumentException("Deep JSON");
            if(take('{')){
                Map<String,Object> m=new LinkedHashMap<>();
                List<String> fields=keys==Keys.FABRIC&&depth==0?new ArrayList<>():null;
                if(!take('}')){
                    do{
                        String k=string();
                        if(!take(':'))throw new IllegalArgumentException("Expected colon");
                        if(fields!=null)fields.add(k);
                        if(keys!=Keys.LAST_WINS&&m.containsKey(k)){
                            if(fields==null||!k.isEmpty()||!"".equals(m.get(k))||peek()!='"'||!string().isEmpty())
                                throw duplicate(k);
                        }else m.put(k,read(depth+1).value);
                    }while(take(','));
                    if(!take('}'))throw new IllegalArgumentException("Expected object end");
                }
                if(fields!=null)removeMarkers(fields,m);
                return new Json(m);
            }
            if(take('[')){
                List<Object> l=new ArrayList<>();
                if(!take(']')){
                    do{l.add(read(depth+1).value);}while(take(','));
                    if(!take(']'))throw new IllegalArgumentException("Expected array end");
                }
                return new Json(l);
            }
            if(peek()=='"')return new Json(string());
            int start=pos;
            while(pos<s.length() && ",]} \t\r\n".indexOf(s.charAt(pos))<0)pos++;
            String t=s.substring(start,pos);
            if(!SCALAR.matcher(t).matches())throw new IllegalArgumentException("Invalid JSON");
            return new Json(t.equals("null")?null:new Scalar(t));
        }
    }
}
