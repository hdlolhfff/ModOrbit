import java.util.*;
import java.util.regex.*;

record Versions(List<Integer> nums,String pre) implements Comparable<Versions>{
    private static final Pattern TERM=Pattern.compile("(>=|<=|>|<|=|~|\\^)?(.+?)((?:\\.[xX*])*)");
    static Versions parse(String raw){
        String[] parts=raw.split("\\+",2)[0].split("-",2);
        if(!parts[0].matches("[0-9]+(\\.[0-9]+)*"))throw new IllegalArgumentException(raw);
        return new Versions(Arrays.stream(parts[0].split("\\.")).map(Integer::parseInt).toList(),parts.length==1?null:parts[1]);
    }
    int num(int i){return i<nums.size()?nums.get(i):0;}
    public int compareTo(Versions b){
        for(int i=0;i<Math.max(nums.size(),b.nums.size());i++){
            int cmp=Integer.compare(num(i),b.num(i));
            if(cmp!=0)return cmp;
        }
        if(pre==null||b.pre==null)return pre==b.pre?0:pre==null?1:-1;
        if(pre.isEmpty()||b.pre.isEmpty())return pre.compareTo(b.pre);
        String[] a1=pre.split("\\."),b1=b.pre.split("\\.");
        for(int i=0;i<Math.min(a1.length,b1.length);i++){
            String x=a1[i],y=b1[i];
            boolean xn=x.matches("[0-9]+"),yn=y.matches("[0-9]+");
            int cmp=xn&&yn?Integer.compare(Integer.parseInt(x),Integer.parseInt(y)):xn?-1:yn?1:x.compareTo(y);
            if(cmp!=0)return cmp;
        }
        return Integer.compare(a1.length,b1.length);
    }
    static boolean accepts(Json rule,String version){
        if(rule.value() instanceof LoaderManifest.Range range)return range.matches(version);
        if(rule.value()==null)return true;
        if(rule.value() instanceof List){
            boolean unknown=false;
            for(Json r:rule.list())try{if(accepts(r,version))return true;}catch(RuntimeException e){unknown=true;}
            if(unknown||rule.list().isEmpty())throw new IllegalArgumentException("Unknown range");
            return false;
        }
        for(String term:rule.toString().trim().split("\\s+")){
            if(term.equals("*")||!version.isBlank()&&term.equals(version))continue;
            Matcher m=TERM.matcher(term);
            if(!m.matches())throw new IllegalArgumentException(term);
            Versions a=parse(version),b=parse(m.group(2));
            int cmp=a.compareTo(b);
            boolean major=a.num(0)==b.num(0),minor=a.num(1)==b.num(1);
            if(!m.group(3).isEmpty()){
                if(m.group(1)!=null&&!m.group(1).equals("="))throw new IllegalArgumentException(term);
                for(int i=0;i<b.nums.size();i++)if(a.num(i)!=b.num(i))return false;
            }else if(!(switch(Objects.toString(m.group(1),"=")){
                case ">="->cmp>=0;case "<="->cmp<=0;case ">"->cmp>0;case "<"->cmp<0;
                case "~"->major&&minor&&cmp>=0;case "^"->major&&cmp>=0;
                default->cmp==0;
            }))return false;
        }
        return true;
    }
}
