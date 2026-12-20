package android.os;
import java.util.concurrent.*;
public final class Looper {
    static final Looper MAIN=new Looper();
    private volatile Thread thread;
    final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,r->{
        Thread t=new Thread(r,"FindTag-callback");
        t.setDaemon(true);
        thread=t;
        return t;
    });
    private Looper(){executor.setRemoveOnCancelPolicy(true);}
    public static Looper getMainLooper(){return MAIN;}
    public static Looper myLooper(){return Thread.currentThread()==MAIN.thread?MAIN:null;}
}
