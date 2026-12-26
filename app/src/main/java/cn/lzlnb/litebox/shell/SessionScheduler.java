package cn.lzlnb.litebox.shell;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.*;
import android.os.*;
import cn.lzlnb.litebox.api.ShellRuntime;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Framework alarm/wake adapters live only in the carrier. No task content is in an Intent. */
final class SessionScheduler implements ShellRuntime.Scheduler {
    private final Context context;
    private final AlarmManager alarms;
    private final BooleanSupplier active;
    private final String action="cn.lzlnb.litebox.TIMER."+UUID.randomUUID();
    private final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"LiteBox-Timer");t.setDaemon(true);return t;});
    private PendingIntent pending;
    private Runnable callback;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Runnable foreground;
    private boolean closed;
    private long generation;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent) {
            if(!action.equals(intent.getAction()))return;
            final Runnable job;final long expected;
            synchronized(SessionScheduler.this) {
                if(closed || !active.getAsBoolean() || callback==null)return;
                job=callback;expected=generation;callback=null;
            }
            PowerManager.WakeLock lock=((PowerManager)context.getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"LiteBox:timer");
            try{lock.acquire(10*60*1000L);}catch(SecurityException ignored){}
            try {worker.execute(()->{
                try {synchronized(SessionScheduler.this){if(closed || expected!=generation || !active.getAsBoolean())return;}job.run();}
                finally {if(lock.isHeld())lock.release();}
            });}catch(java.util.concurrent.RejectedExecutionException ignored){if(lock.isHeld())lock.release();}
        }
    };
    SessionScheduler(Context context,BooleanSupplier active) {
        this.context=context;this.active=active;alarms=(AlarmManager)context.getSystemService(Context.ALARM_SERVICE);
        IntentFilter filter=new IntentFilter(action);
        if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver,filter);
    }
    public boolean exact(){return Build.VERSION.SDK_INT<31 || alarms.canScheduleExactAlarms();}
    public synchronized void schedule(long at,Runnable job) {
        if(closed || !active.getAsBoolean())throw new IllegalStateException("Shell session is closed");
        cancel();callback=job;
        pending=PendingIntent.getBroadcast(context,0,new Intent(action).setPackage(context.getPackageName()),PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        try {
            if(exact())alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending);
        } catch(SecurityException denied) {alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending);}
        // Alarm delivery may be batched without exact-alarm permission. While awake,
        // the main loop provides the same one-shot delivery; callback consumption is atomic.
        foreground=()->receiver.onReceive(context,new Intent(action));
        main.postDelayed(foreground,Math.max(1,at-System.currentTimeMillis()));
    }
    public synchronized void cancel(){generation++;callback=null;if(foreground!=null){main.removeCallbacks(foreground);foreground=null;}if(pending!=null){alarms.cancel(pending);pending.cancel();pending=null;}}
    synchronized void close(){if(closed)return;cancel();closed=true;context.unregisterReceiver(receiver);worker.shutdownNow();}
}
