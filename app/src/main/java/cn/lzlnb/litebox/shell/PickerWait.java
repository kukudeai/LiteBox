package cn.lzlnb.litebox.shell;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;

final class PickerWait implements ViewTreeObserver.OnWindowFocusChangeListener {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable cancelled;
    private final Runnable timeout;
    private ViewTreeObserver observer;

    PickerWait(Runnable cancelled) {
        this(cancelled, cancelled);
    }

    PickerWait(Runnable cancelled, Runnable timeout) {
        this.cancelled = cancelled::run;
        this.timeout = timeout;
    }

    void start(View source) {
        if (source != null) {
            observer = source.getViewTreeObserver();
            if (observer.isAlive()) observer.addOnWindowFocusChangeListener(this);
        }
        main.postDelayed(timeout, 120_000);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        // QQ can dismiss its launch confirmation without producing an activity result.
        main.removeCallbacks(cancelled);
        if (focused) main.postDelayed(cancelled, 500);
    }

    void close() {
        main.removeCallbacks(cancelled);
        main.removeCallbacks(timeout);
        if (observer != null && observer.isAlive()) observer.removeOnWindowFocusChangeListener(this);
        observer = null;
    }
}
