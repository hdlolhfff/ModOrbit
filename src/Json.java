import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

record Json(Object value) {
    static Json parse(String s) {
        var p=new Parser(s.startsWith("\uFEFF")?s.substring(1):s);
        Json j=p.read(0);
        if(p.pos<p.s.length() && !p.s.substring(p.pos).isBlank()) throw new IllegalArgumentException("Trailing JSON");
        return j;
    }
    Json get(String k){return new Json(value instanceof Map<?,?> m?m.get(k):null);}
    String str(String k){return get(k).toString();}
    public String toString(){return value==null?"":value.toString();}
    List<Json> list(){return value instanceof List<?> l?l.stream().map(Json::new).toList():List.of();}
    boolean has(String s){return list().contains(new Json(s));}
    Set<String> keys(){return value instanceof Map<?,?> m?new HashSet<>(m.keySet().stream().map(Object::toString).toList()):new HashSet<>();}
    static class Parser {
        String s; int pos;
        Parser(String s){this.s=s;}
        char peek(){while(Character.isWhitespace(s.charAt(pos)))pos++;return s.charAt(pos);}
        boolean take(char c){if(peek()!=c)return false;pos++;return true;}
        String string(){
            if(!take('"'))throw new IllegalArgumentException("Expected string");
            var b=new StringBuilder();
            while(true){
                char c=s.charAt(pos++);
                if(c=='"')return b.toString();
                if(c=='\\'){
                    c=s.charAt(pos++);
                    if(c=='u'){c=(char)Integer.parseInt(s.substring(pos,pos+4),16);pos+=4;}
                    else c="\"\\/\b\f\n\r\t".charAt("\"\\/bfnrt".indexOf(c));
                }
                b.append(c);
            }
        }
        Json read(int depth){
            if(depth>100)throw new IllegalArgumentException("Deep JSON");
            if(take('{')){
                Map<String,Object> m=new LinkedHashMap<>();
                if(!take('}')){
                    do{String k=string();if(!take(':'))throw new IllegalArgumentException("Expected colon");
                       m.put(k,read(depth+1).value);}while(take(','));
                    if(!take('}'))throw new IllegalArgumentException("Expected object end");
                }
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
            if(!t.matches("null|true|false|-?[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?"))throw new IllegalArgumentException("Invalid JSON");
            return new Json(t.equals("null")?null:t);
        }
    }
}
