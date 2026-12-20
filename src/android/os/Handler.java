package android.os;
import java.util.*;
import java.util.concurrent.*;
public final class Handler {
    final Looper looper;
    private final Map<Runnable,List<ScheduledFuture<?>>> tasks=new IdentityHashMap<>();
    public Handler(Looper l){looper=l;}
    public Looper getLooper(){return looper;}
    public boolean post(Runnable r){return postDelayed(r,0);}
    public synchronized boolean postDelayed(Runnable r,long ms){
        ScheduledFuture<?>[] slot=new ScheduledFuture<?>[1];
        Runnable action=()->{
            synchronized(this){
                List<ScheduledFuture<?>> items=tasks.get(r);
                if(items==null || !items.remove(slot[0]))return;
                if(items.isEmpty())tasks.remove(r);
            }
            r.run();
        };
        slot[0]=looper.executor.schedule(action,ms,TimeUnit.MILLISECONDS);
        tasks.computeIfAbsent(r,k->new ArrayList<>()).add(slot[0]);
        return true;
    }
    public synchronized void removeCallbacks(Runnable r){
        List<ScheduledFuture<?>> items=tasks.remove(r);
        if(items!=null)for(var task:items)task.cancel(false);
    }
}
