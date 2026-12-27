import java.io.*;
import java.util.*;
import java.util.concurrent.*;

// Only independent reads and inspections run here. Join a bounded batch before
// the resolver mutates ownership, exclusions, dependencies or staged files.
final class PreviewWork implements AutoCloseable {
    static final int PAGES=8, PAGE_WINDOW=32;
    // Leave headroom for nested archives and the rest of the staged plan.
    static final int ARCHIVES=(int)Math.clamp(Runtime.getRuntime().maxMemory()/(768L<<20),1,5);
    interface Task<I,O> { O run(I input)throws Exception; }
    record Result<T>(T value,Exception failure){
        T get()throws Exception{
            if(failure!=null)throw failure;
            return value;
        }
    }
    static void checkpoint()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
    }
    private static <I,O> Result<O> one(I item,Task<I,O> task){
        try{return new Result<>(task.run(item),null);}
        catch(Exception failure){return new Result<>(null,failure);}
    }
    // Lazily starts at most PAGES workers. One preview owns all of them and
    // joins them before returning the plan, including on failure or cancel.
    private final ExecutorService pool=Executors.newFixedThreadPool(PAGES,
        Thread.ofPlatform().daemon().name("ModOrbit verification ",0).factory());
    public void close(){pool.close();}
    <I,O> List<Result<O>> batch(List<I> items,Task<I,O> task)throws IOException{
        if(items.size()>PAGE_WINDOW)throw new IllegalArgumentException("Preview batch too large");
        checkpoint();
        if(items.isEmpty())return List.of();
        if(items.size()==1)return List.of(one(items.getFirst(),task));
        var jobs=new ArrayList<Future<Result<O>>>();
        var results=new ArrayList<Result<O>>();
        try{
            for(I item:items)jobs.add(pool.submit(()->one(item,task)));
            for(var job:jobs)results.add(job.get());
            return results;
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Preview interrupted");
        }catch(ExecutionException ex){
            if(ex.getCause() instanceof Error fatal)throw fatal;
            throw new IOException("Preview worker stopped",ex.getCause());
        }finally{
            if(results.size()!=items.size()){
                pool.shutdownNow();
                close();
            }
        }
    }
}
