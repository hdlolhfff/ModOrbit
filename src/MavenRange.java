import java.util.regex.*;

// Maven ranges used in Forge-family metadata. Unknown qualifier ordering fails closed.
record MavenRange(String expression) {
    private static final Pattern INTERVAL=Pattern.compile("([\\[(])\\s*([a-zA-Z0-9.+_-]*)(?:\\s*,\\s*([a-zA-Z0-9.+_-]*))?\\s*([)\\]])");

    MavenRange {
        expression=expression.trim();
        if(!expression.isEmpty()&&!expression.equals("*")&&
            (expression.startsWith("[")||expression.startsWith("(")))parse(expression);
        else if(!expression.isEmpty()&&!expression.equals("*"))Versions.parse(expression);
    }

    boolean accepts(String version) {
        if(expression.isEmpty()||expression.equals("*"))return true;
        if(version.isBlank())return false;
        if(!expression.startsWith("[")&&!expression.startsWith("("))return compare(version,expression)==0;
        for(Matcher range:parse(expression)){
            String low=range.group(2),high=range.group(3);
            if(high==null){
                if(compare(version,low)==0)return true;
                continue;
            }
            int a=low.isEmpty()?1:compare(version,low),b=high.isEmpty()?-1:compare(version,high);
            if((a>0||a==0&&range.group(1).equals("["))&&(b<0||b==0&&range.group(4).equals("]")))return true;
        }
        return false;
    }

    private static java.util.List<Matcher> parse(String text){
        var intervals=new java.util.ArrayList<Matcher>();
        int start=0;
        while(start<text.length()){
            Matcher next=INTERVAL.matcher(text);
            next.region(start,text.length());
            if(!next.lookingAt())throw new IllegalArgumentException("Invalid Maven range "+text);
            String low=next.group(2),high=next.group(3);
            if((high==null&&(!next.group(1).equals("[")||!next.group(4).equals("]")||low.isEmpty()))||
                (high!=null&&((low.isEmpty()&&next.group(1).equals("["))||(high.isEmpty()&&next.group(4).equals("]")))))
                throw new IllegalArgumentException("Invalid Maven bounds "+text);
            if(!low.isEmpty())Versions.parse(low);
            if(high!=null&&!high.isEmpty())Versions.parse(high);
            intervals.add(next);
            start=next.end();
            if(start==text.length())break;
            if(text.charAt(start++)!=',')throw new IllegalArgumentException("Invalid Maven range union "+text);
            while(start<text.length()&&Character.isWhitespace(text.charAt(start)))start++;
            if(start==text.length())throw new IllegalArgumentException("Unfinished Maven range "+text);
        }
        return intervals;
    }

    private static int compare(String left,String right) {
        if(left.equalsIgnoreCase(right))return 0;
        if(left.contains("+")||right.contains("+"))
            throw new IllegalArgumentException("Unverified Maven build-qualified version ordering.");
        var a=Versions.parse(left);var b=Versions.parse(right);
        int result=new Versions(a.nums(),null).compareTo(new Versions(b.nums(),null));
        if(result!=0)return result;
        if(a.pre()==null&&b.pre()==null)return 0;
        if(a.pre()!=null&&a.pre().matches("(?i)(alpha|beta|rc|snapshot)(?:[.-]?[0-9]+)?")&&b.pre()==null)return -1;
        if(b.pre()!=null&&b.pre().matches("(?i)(alpha|beta|rc|snapshot)(?:[.-]?[0-9]+)?")&&a.pre()==null)return 1;
        throw new IllegalArgumentException("Unverified Maven version ordering: "+left+" / "+right);
    }

    @Override public String toString(){return expression;}
}
