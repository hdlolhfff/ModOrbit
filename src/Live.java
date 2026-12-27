import java.util.*;
class Live extends Resolver{
    Live(String game){super(game,"fabric");}
    public static void main(String[] args)throws Exception{
        Map<String,String> cache=new HashMap<>();
        for(String game:args){
            Live r=new Live(game);r.cache=cache;
            for(Json m:inventory())r.add(id(m),"");
            r.settleSelections();
            r.prune();
            System.out.println(game+" resolved "+r.files.size()+" skipped "+r.failed.size());
            r.files.forEach((k,f)->System.out.println("READY "+k+" "+f.version()+" "+f.name()));
            r.failed.forEach((k,s)->System.out.println("SKIP "+k+" "+s));
        }
    }
}
