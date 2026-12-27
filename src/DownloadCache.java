import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;

// Process-local, bounded by both bytes and count. Only public downloads enter
// these stores. Local JARs, ownership and resolver decisions are never cached.
final class DownloadCache {
    private record Entry(String validator,byte[] data){}
    private static final class Store {
        private final LinkedHashMap<String,Entry> lru=new LinkedHashMap<>(64,.75f,true);
        private final long budget;
        private long bytes;
        Store(long budget){this.budget=budget;}
        synchronized Entry get(String url){return lru.get(url);}
        synchronized void put(String url,String validator,byte[] data){
            if(data.length>budget)return;
            Entry old=lru.put(url,new Entry(validator,data));
            bytes+=data.length-(old==null?0:old.data.length);
            while(bytes>budget||lru.size()>512)bytes-=lru.pollFirstEntry().getValue().data.length;
        }
    }
    private static final long heap=Runtime.getRuntime().maxMemory();
    private static final Store pages=new Store(Math.min(64L<<20,heap/32));
    private static final Store jars=new Store(Math.min(256L<<20,heap/10));
    private final LongAdder hits=new LongAdder(),saved=new LongAdder(),fresh=new LongAdder();
    private final LongAdder localHits=new LongAdder(),localBytes=new LongAdder();
    private LocalMods local;
    void useLocal(LocalMods index){local=index;}
    private boolean shared;
    void shareSession(){shared=true;}
    interface Fetch { byte[] read()throws IOException; }
    byte[] archive(String url,String hash,Fetch fetch)throws IOException{
        return archive(url,hash,"",-1,fetch);
    }
    byte[] archive(String url,String hash,String name,long size,Fetch fetch)throws IOException{
        PreviewWork.checkpoint();
        Entry found=shared?jars.get(url):null;
        if(found!=null&&found.validator.equals(hash)&&ManagedJars.hash(found.data,"SHA-512").equals(hash)){
            hits.increment();saved.add(found.data.length);
            return found.data;
        }
        if(local!=null){
            byte[] copy=local.find(name,size,hash);
            if(copy!=null){
                localHits.increment();localBytes.add(copy.length);
                return copy;
            }
        }
        PreviewWork.checkpoint();
        byte[] bytes=fetch.read();
        if(bytes==null||bytes.length>Resolver.LIMIT||!ManagedJars.hash(bytes,"SHA-512").equals(hash))
            throw Resolver.skip("Download SHA-512 mismatch.");
        fresh.increment();
        if(shared)jars.put(url,hash,bytes);
        return bytes;
    }
    // A cached release list is usable only after the same endpoint confirms
    // it with HTTP 304. Never use stale data when a server is unavailable.
    record Page(String tag,byte[] body){}
    Page prior(String url){
        Entry page=shared?pages.get(url):null;
        return page==null?null:new Page(page.validator,page.data);
    }
    void remember(String url,String tag,byte[] body){
        if(shared&&tag!=null&&tag.matches("\"[!#-~]{1,200}\""))pages.put(url,tag,body);
    }
    byte[] confirmed(Page page){
        hits.increment();saved.add(page.body.length);
        return page.body;
    }
    String summary(){
        return String.format(Locale.ROOT,
            "Local JARs reused   %d (%.1f MiB)   /   Downloaded   %d%nSession cache hits   %d   /   Transfer saved   %.1f MiB",
            localHits.sum(),localBytes.sum()/1048576.0,fresh.sum(),hits.sum(),(localBytes.sum()+saved.sum())/1048576.0);
    }
}
