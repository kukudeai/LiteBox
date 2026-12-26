package cn.lzlnb.litebox.shell;


import android.annotation.SuppressLint;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.MediaCodec;
import android.media.MediaMuxer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Chronometer;


import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;


final class ScreenRecorderHooks {
    private static cn.lzlnb.litebox.api.HostHooks hooks;
    private static Field codecField;
    private static boolean supportIsland;
    private static long recordingGeneration;
    private static final String ACTION_TOGGLE_PAUSE = "cn.lzlnb.litebox.action.RECORDER_TOGGLE_PAUSE";
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final HashMap<String, Long> lastPtsByTrack = new HashMap<>();

    private static volatile Application app;
    private static volatile ClassLoader appClassLoader;
    private static volatile Notification recorderNotification;
    private static volatile Long baseElapsedRealtime;
    private static volatile boolean paused;
    private static volatile long pauseStartElapsedRealtime;
    private static volatile long pauseStartMicros;
    private static volatile long accumulatedPauseElapsed;
    private static volatile long accumulatedPauseMicros;
    @SuppressLint("StaticFieldLeak")
    private static volatile Chronometer panelChronometer;
    private static volatile Boolean lastIslandPaused;
    @SuppressLint("StaticFieldLeak")
    private static volatile RefreshState pendingRefreshState;
    private static volatile RefreshTicker refreshTicker;
    private static volatile boolean panelHookInstalled;
    private static volatile PauseToggleReceiver pauseToggleReceiver;

    // 缓存：图标、Action、反射，只构建一次
    private static Icon iconPlay, iconPause, iconStop, iconTimer, iconTickerDot, iconApp;
    private static Notification.Action actionResume, actionPauseBtn, actionStopBtn;

    //缓存方法
    private static Object sxw;

    static void install(Application application, cn.lzlnb.litebox.api.HostHooks access) throws Throwable {
        // Island controls require a non-exported runtime receiver.
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        hooks=access;app=application;appClassLoader=application.getClassLoader();
        Class<?> properties=hooks.type("android.os.SystemProperties");
        supportIsland=Boolean.TRUE.equals(hooks.call(hooks.method(properties,"getBoolean",boolean.class,String.class,boolean.class),null,"persist.sys.feature.island",false));
        if(!supportIsland){android.util.Log.i("LiteBox", "recorder island unavailable on this device");return;}
        Method video=hooks.unique(hooks.findStrings("", "VideoRecorder", "videoRecord start"));
        Class<?> recorderType=video.getDeclaringClass();
        codecField=hooks.fieldOfType(recorderType,MediaCodec.class);
        java.util.Set<Class<?>> panelTypes=new java.util.HashSet<>();
        for(Method anchor:hooks.findStrings("", "Configuration changed")){
            Class<?> owner=anchor.getDeclaringClass();
            if(hooks.fieldsOfType(owner,Chronometer.class).size()==1)panelTypes.add(owner);
        }
        if(panelTypes.size()!=1)throw new NoSuchMethodException("Recorder panel is not unique");
        Class<?> panel=panelTypes.iterator().next();
        java.util.List<Method> updates=new java.util.ArrayList<>();
        for(Method method:hooks.methods(panel))if(hooks.returns(method)==void.class&&java.util.Arrays.equals(hooks.parameters(method),new Class<?>[]{int.class,long.class}))updates.add(method);
        Method panelUpdate=hooks.unique(updates);
        // View panels inherit Context fields; notifications use the owning Application.
        Field chrono=hooks.fieldOfType(panel,Chronometer.class);
        hooks.begin();
        try{
            for(var ctor:hooks.constructors(recorderType))hooks.hook(ctor,null,guard(call->{sxw=call.receiver();}));
            HookCallback foreground=new StartForegroundHook();
            hook(hooks.method(android.app.Service.class,"startForeground",void.class,int.class,Notification.class),foreground);
            hook(hooks.method(android.app.Service.class,"startForeground",void.class,int.class,Notification.class,int.class),foreground);
            HookCallback stop=new StopForegroundHook();
            hook(hooks.method(android.app.Service.class,"stopForeground",void.class,boolean.class),stop);
            hook(hooks.method(android.app.Service.class,"stopForeground",void.class,int.class),stop);
            hook(hooks.method(MediaMuxer.class,"writeSampleData",void.class,int.class,java.nio.ByteBuffer.class,MediaCodec.BufferInfo.class),new WriteSampleDataHook());
            hook(hooks.method(MediaMuxer.class,"stop",void.class),new MuxerStopHook());
            hook(panelUpdate,new PanelStateHook(null,chrono));
            hooks.commit();
        }catch(Throwable failure){hooks.rollback();throw failure;}
        if(pauseToggleReceiver==null){
            PauseToggleReceiver receiver=new PauseToggleReceiver();
            IntentFilter filter=new IntentFilter(ACTION_TOGGLE_PAUSE);
            application.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
            pauseToggleReceiver=receiver;
        }
        hooks.finishDiscovery();
        android.util.Log.i("LiteBox", "recorder ready");
    }

    private static cn.lzlnb.litebox.api.ShellRuntime.HookCallback guard(cn.lzlnb.litebox.api.ShellRuntime.HookCallback callback){
        return call->{try{callback.invoke(call);}catch(Throwable error){android.util.Log.w("LiteBox", "Recorder callback: " + error.getClass().getSimpleName());}};
    }
    private static void hook(java.lang.reflect.Member member,HookCallback callback)throws Throwable{
        hooks.hook(member,guard(callback::beforeHookedMethod),guard(callback::afterHookedMethod));
    }
    private abstract static class HookCallback {
        protected void beforeHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall call)throws Throwable{}
        protected void afterHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall call)throws Throwable{}
    }

    // ========== 状态管理 ==========

    private static void clearRecordingState() {
        synchronized (ScreenRecorderHooks.class) {
            recordingGeneration++;
            baseElapsedRealtime = null;
            paused = false;
            pauseStartElapsedRealtime = 0L;
            pauseStartMicros = 0L;
            accumulatedPauseElapsed = 0L;
            accumulatedPauseMicros = 0L;
            lastIslandPaused = null;
            lastPtsByTrack.clear();
            panelChronometer = null;
        }
        pendingRefreshState = null;
        if (refreshTicker != null) mainHandler.removeCallbacks(refreshTicker);
        refreshTicker = null;
    }

    // ========== 时间计算 ==========

    private static long elapsedMsForDisplay(long fallbackBase) {
        synchronized (ScreenRecorderHooks.class) {
            long pauseOff = accumulatedPauseElapsed;
            long now = paused ? pauseStartElapsedRealtime : SystemClock.elapsedRealtime();
            Chronometer ch = panelChronometer;
            if (ch != null) {
                long chronoBase = ch.getBase();
                if (chronoBase >= 1L) return Math.max(0L, now - chronoBase - pauseOff);
            }
            long offset = baseElapsedRealtime != null ? pauseOff : 0L;
            return Math.max(0L, now - fallbackBase - offset);
        }
    }

    private static String formatElapsed(long ms) {
        long t = Math.max(0L, ms / 1000L);
        long h = t / 3600, m = (t % 3600) / 60, s = t % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) : String.format(Locale.ROOT, "%02d:%02d", m, s);
    }

    // ========== 面板查找 ==========

    // ========== 图标（懒加载缓存）==========

    private static void ensureIcons(Context ctx) {
        if (iconPlay != null) return;
        int sz = dp(ctx, 64f);
        iconPlay = makeCircleIcon(sz, (c, p, center, size) -> {
            p.setColor(Color.WHITE);
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(new android.graphics.CornerPathEffect(size * 0.03f));
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(size * 0.41f, size * 0.3f);
            path.lineTo(size * 0.67f, center);
            path.lineTo(size * 0.41f, size * 0.7f);
            path.close();
            c.drawPath(path, p);
        });
        iconPause = makeCircleIcon(sz, (c, p, center, size) -> {
            p.setColor(Color.WHITE);
            p.setStyle(Paint.Style.FILL);
            float barW = size * 0.09f, barH = size * 0.34f, top = (size - barH) / 2f, r = barW * 0.3f;
            c.drawRoundRect(new RectF(center - barW - size * 0.05f, top, center - size * 0.05f, top + barH), r, r, p);
            c.drawRoundRect(new RectF(center + size * 0.05f, top, center + barW + size * 0.05f, top + barH), r, r, p);
        });
        iconStop = makeCircleIcon(sz, (c, p, center, size) -> {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.parseColor("#FFFA311B"));
            float side = size * 0.25f, top = (size - side) / 2f, r = size * 0.05f;
            c.drawRoundRect(new RectF(top, top, top + side, top + side), r, r, p);
        });
        iconTimer = makeTimerIcon(ctx);
        iconTickerDot = makeTickerDotIcon(ctx);
        iconApp = makeAppIcon(ctx);
    }

    private static Icon makeCircleIcon(int size, IconDrawer drawer) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float center = size / 2f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.BLACK);
        c.drawCircle(center, center, size * 0.39f, p);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(size * 0.06f);
        c.drawCircle(center, center, size * 0.39f, p);
        drawer.draw(c, p, center, size);
        return Icon.createWithBitmap(b);
    }

    private interface IconDrawer {
        void draw(Canvas c, Paint p, float center, int size);
    }

    private static Icon makeTimerIcon(Context ctx) {
        int size = dp(ctx, 64f);
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.parseColor("#FF453A"));
        c.drawCircle(size / 2f, size / 2f, size * 0.46f, p);
        p.setColor(Color.WHITE);
        float side = size * 0.3f, top = (size - side) / 2f, r = size * 0.07f;
        c.drawRoundRect(new RectF(top, top, top + side, top + side), r, r, p);
        return Icon.createWithBitmap(b);
    }

    private static Icon makeTickerDotIcon(Context ctx) {
        int size = dp(ctx, 44f);
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.parseColor("#FF4D46"));
        c.drawCircle(size / 2f, size / 2f, size * 0.2f, p);
        return Icon.createWithBitmap(b);
    }

    private static Icon makeAppIcon(Context ctx) {
        try {
            Drawable drawable = ctx.getApplicationInfo().loadIcon(ctx.getPackageManager());
            if (drawable == null) return null;
            int size = dp(ctx, 44f);
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            int inset = Math.max(1, (int) (size * 0.08f));
            drawable.setBounds(inset, inset, size - inset, size - inset);
            drawable.draw(c);
            return Icon.createWithBitmap(b);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int dp(Context ctx, float value) {
        return (int) (ctx.getResources().getDisplayMetrics().density * value + 0.5f);
    }

    // ========== Actions（懒加载缓存）==========

    private static void ensureActions(Context ctx) {
        if (actionResume != null) return;
        try {
            Intent intent = new Intent(ACTION_TOGGLE_PAUSE).setPackage(ctx.getPackageName());
            @SuppressLint("WrongConstant") PendingIntent pi = PendingIntent.getBroadcast(ctx, 1002, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            actionResume = new Notification.Action.Builder(iconPlay, "继续", pi).build();
            actionPauseBtn = new Notification.Action.Builder(iconPause, "暂停", pi).build();
        } catch (Throwable ignored) {
        }
        try {
            Intent stopIntent = new Intent().setClassName(ctx.getPackageName(), "com.miui.screenrecorder.service.RecorderService");
            stopIntent.putExtra("stop_screenrecorder", true);
            @SuppressLint("WrongConstant") PendingIntent pi = PendingIntent.getService(ctx, 1001, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            actionStopBtn = new Notification.Action.Builder(iconStop, "结束", pi).build();
        } catch (Throwable ignored) {
        }
    }

    // ========== 灵动岛支持检测 ==========


    private static boolean isSupportIsland(){return supportIsland;}

    private static void setExtraNotifFlag(Notification notification,String name,boolean value){
        try{
            Object extra=hooks.get(notification,"extraNotification");
            if(extra!=null)hooks.invoke(extra,name,value);
        }catch(Throwable ignored){}
    }

    // ========== JSON 参数构建 ==========

    private static String buildFocusParam(long baseElapsed, boolean isPaused) {
        try {
            long elapsedMs = elapsedMsForDisplay(baseElapsed);
            long currentWall = System.currentTimeMillis();
            long startWall = currentWall - elapsedMs;
            String duration = formatElapsed(elapsedMs);
            String status = isPaused ? "已暂停" : "录制中";
            String smallPic = isPaused ? "miui.focus.pic_pause" : "miui.focus.pic_timer";
            String largePic = "miui.focus.pic_large_v2";

            JSONObject largePicInfo = new JSONObject().put("type", 1).put("pic", largePic);
            if (!isPaused) largePicInfo.put("autoplay", true);

            JSONObject sameWidthDigitInfo;
            if (isPaused) {
                sameWidthDigitInfo = new JSONObject().put("digit", duration).put("highlightColor", "#FFFFFF");
            } else {
                sameWidthDigitInfo = new JSONObject().put("timerInfo", new JSONObject().put("timerType", 1).put("timerWhen", startWall).put("timerSystemCurrent", currentWall));
            }

            JSONObject islandArea = new JSONObject().put("islandProperty", 2).put("islandOrder", false).put("expandedTime", 5).put("bigIslandArea", new JSONObject().put("imageTextInfoLeft", new JSONObject().put("type", 1).put("picInfo", largePicInfo).put("textInfo", new JSONObject().put("title", status).put("showHighlightColor", false))).put("sameWidthDigitInfo", sameWidthDigitInfo)).put("smallIslandArea", new JSONObject().put("picInfo", new JSONObject().put("type", 1).put("pic", smallPic))).put("islandTimeout", 43200);

            JSONObject v2 = new JSONObject().put("protocol", 1).put("ticker", status).put("tickerPic", "miui.focus.pic_ticker").put("updatable", true).put("reopen", "close").put("enableFloat", false).put("aodTitle", status).put("aodPic", "miui.focus.pic_ticker").put("actions", new JSONArray().put(new JSONObject().put("action", "miui.focus.action_1").put("clickWithCollapse", true)).put(new JSONObject().put("action", "miui.focus.action_2").put("clickWithCollapse", true))).put("param_island", islandArea).put("iconTextInfo", new JSONObject().put("title", duration).put("content", status).put("colorTitle", "#000000").put("colorTitleDark", "#FFFFFF").put("colorContent", "#99000000").put("colorContentDark", "#80FFFFFF").put("animIconInfo", new JSONObject().put("type", 0).put("src", largePic))).put("business", "screen_record").put("hideDeco", true).put("islandFirstFloat", false);

            return new JSONObject().put("param_v2", v2).put("isShowNotification", true).toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    // The recorder owns the existing notification. Only its own context and
    // runtime permission apply here. The standalone activity posts nothing.
    @SuppressLint("NotificationPermission")
    private static boolean updateNotification(Context context, Notification notification) {
        if (!"com.miui.screenrecorder".equals(context.getPackageName()) ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return false;
        manager.notify(110, notification);
        return true;
    }

    // ========== 刷新通知 ==========

    private static boolean refreshIslandNotification(Context context, Notification notification, long baseElapsed) {
        try {
            if (!isSupportIsland() || recorderNotification!=notification) return false;
            if(notification.extras==null)notification.extras=new Bundle();

            ensureIcons(context);
            ensureActions(context);

            Bundle pics = new Bundle();
            pics.putParcelable("miui.focus.pic_timer", iconTimer);
            pics.putParcelable("miui.focus.pic_ticker", iconTickerDot);
            pics.putParcelable("miui.focus.pic_pause", iconPause);
            pics.putParcelable("miui.focus.pic_play", iconPlay);
            pics.putParcelable("miui.focus.pic_imageText", iconTimer);
            pics.putParcelable("miui.focus.pic_large_v2", iconApp != null ? iconApp : (paused ? iconPause : iconTimer));
            notification.extras.putBundle("miui.focus.pics", pics);

            Bundle actionBundle = new Bundle();
            Notification.Action toggle = paused ? actionResume : actionPauseBtn;
            if (toggle != null) actionBundle.putParcelable("miui.focus.action_1", toggle);
            if (actionStopBtn != null)
                actionBundle.putParcelable("miui.focus.action_2", actionStopBtn);
            if (!actionBundle.isEmpty())
                notification.extras.putBundle("miui.focus.actions", actionBundle);

            notification.extras.putBoolean("miui.showAction", true);
            notification.extras.putBoolean("miui.expandableOnKeyguard", true);
            notification.extras.putString("miui.focus.param", buildFocusParam(baseElapsed, paused));

            boolean stateChanged = lastIslandPaused == null || lastIslandPaused != paused;
            lastIslandPaused = paused;
            if (stateChanged) {
                notification.flags &= ~0x8;
                setExtraNotifFlag(notification, "setEnableFloat", true);
            } else {
                notification.flags |= 0x8;
                setExtraNotifFlag(notification, "setEnableFloat", false);
            }

            setExtraNotifFlag(notification, "setEnableKeyguard", true);
            if (!updateNotification(context, notification)) return false;

            if (paused) {
                pendingRefreshState = null;
                if (refreshTicker != null) mainHandler.removeCallbacks(refreshTicker);
                refreshTicker = null;
            } else {
                Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
                pendingRefreshState = new RefreshState(appCtx, notification, baseElapsed,recordingGeneration);
                if (refreshTicker == null) refreshTicker = new RefreshTicker();
                long remain = 1000L - (SystemClock.elapsedRealtime() % 1000L);
                mainHandler.removeCallbacks(refreshTicker);
                mainHandler.postDelayed(refreshTicker, Math.max(200L, remain));
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void clearIslandNotification(Context context, Notification notification) {
        if (context == null || notification == null) return;
        try {
            pendingRefreshState = null;
            if (refreshTicker != null) mainHandler.removeCallbacks(refreshTicker);
            refreshTicker = null;
            notification.extras.remove("miui.focus.param");
            notification.extras.remove("miui.focus.actions");
            notification.extras.remove("miui.focus.pics");
            notification.extras.remove("miui.showAction");
            notification.extras.remove("miui.expandableOnKeyguard");
            notification.flags &= ~0x8;
            lastIslandPaused = null;
            setExtraNotifFlag(notification, "setEnableFloat", false);
            updateNotification(context, notification);
        } catch (Throwable ignored) {
        }
    }

    // ========== 暂停/继续广播 ==========

    private static final class PauseToggleReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_TOGGLE_PAUSE.equals(intent.getAction())) return;

            final Application application = app;
            final Notification notification = recorderNotification;

            synchronized (ScreenRecorderHooks.class) {
                if (baseElapsedRealtime == null) return;
                long nowElapsed = SystemClock.elapsedRealtime();
                long nowMicros = SystemClock.elapsedRealtimeNanos() / 1000L;
                if (!paused) {
                    paused = true;
                    pauseStartElapsedRealtime = nowElapsed;
                    pauseStartMicros = nowMicros;
                } else {
                    accumulatedPauseElapsed += Math.max(0L, nowElapsed - pauseStartElapsedRealtime);
                    accumulatedPauseMicros += Math.max(0L, nowMicros - pauseStartMicros);
                    paused = false;
                    pauseStartElapsedRealtime = 0L;
                    pauseStartMicros = 0L;
                }
            }

            if (application != null && notification != null && baseElapsedRealtime != null) {
                refreshIslandNotification(application, notification, baseElapsedRealtime);
            }

            final ClassLoader cl = appClassLoader;
            if (cl != null) {
                new Thread(() -> {
                    try {
                        forceRequestSync();
                    } catch (Throwable ignored) {
                    }
                }).start();
            }
        }
    }

    private static void forceRequestSync() {
        try {
            Bundle params = new Bundle();
            params.putInt("request-sync", 0);
            MediaCodec sl = sxw==null?null:(MediaCodec)hooks.read(codecField,sxw);
            if(sl==null)return;
            sl.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    // ========== Hook 实现 ==========

    private static final class StartForegroundHook extends HookCallback {
        @Override
        protected void beforeHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall param) {
            if (!"com.miui.screenrecorder.service.RecorderService".equals(param.receiver().getClass().getName()))
                return;
            if (((Integer) param.arguments()[0]) != 110) return;
            if(recorderNotification!=null){recorderNotification=(Notification)param.arguments()[1];return;}
            recorderNotification = (Notification) param.arguments()[1];
            recordingGeneration++;
            synchronized (ScreenRecorderHooks.class) {
                baseElapsedRealtime = null;
                paused = false;
                pauseStartElapsedRealtime = 0L;
                pauseStartMicros = 0L;
                accumulatedPauseElapsed = 0L;
                accumulatedPauseMicros = 0L;
                lastIslandPaused = null;
                lastPtsByTrack.clear();
                panelChronometer = null;
            }
            // Notification 对象换了，清除图标/Action 缓存让下次重建
            iconPlay = null;
            actionResume = null;
        }
    }

    private static final class StopForegroundHook extends HookCallback {
        @Override
        protected void beforeHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall param) {
            if (!"com.miui.screenrecorder.service.RecorderService".equals(param.receiver().getClass().getName()))
                return;
            Context context = param.receiver() instanceof Context ? (Context) param.receiver() : app;
            clearIslandNotification(context, recorderNotification);
            recorderNotification = null;
            sxw=null;
            clearRecordingState();
        }
    }

    private static final class WriteSampleDataHook extends HookCallback {
        @Override
        protected void beforeHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall param) {
            if (baseElapsedRealtime == null) return;
            Object arg2 = param.arguments()[2];
            if (!(arg2 instanceof MediaCodec.BufferInfo info)) return;
            MediaMuxer muxer = (MediaMuxer) param.receiver();
            int track = (Integer) param.arguments()[0];
            synchronized (ScreenRecorderHooks.class) {
                if (baseElapsedRealtime == null) return;
                if (paused) {
                    param.result(null);
                    return;
                }
                long ptsUs = Math.max(0L, info.presentationTimeUs - accumulatedPauseMicros);
                String key = System.identityHashCode(muxer) + ":" + track;
                Long last = lastPtsByTrack.get(key);
                if (last != null && ptsUs <= last) ptsUs = last + 1L;
                info.presentationTimeUs = ptsUs;
                lastPtsByTrack.put(key, ptsUs);
            }
        }
    }

    private static final class MuxerStopHook extends HookCallback {
        @Override
        protected void afterHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall param) {
            clearRecordingState();
        }
    }

    private static final class PanelStateHook extends HookCallback {
        private final Field contextField;
        private final Field chronometerField;

        PanelStateHook(Field contextField, Field chronometerField) {
            this.contextField = contextField;
            this.chronometerField = chronometerField;
        }

        @Override
        protected void afterHookedMethod(cn.lzlnb.litebox.api.ShellRuntime.HookCall param) {
            Application application = app;
            Context panelCtx = null;
            Chronometer chronometer = null;
            android.view.View rootView = param.receiver() instanceof android.view.View ? (android.view.View) param.receiver() : null;
            try {
                if (contextField != null) {
                    Object c = hooks.read(contextField,param.receiver());
                    if (c instanceof Context) panelCtx = (Context) c;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (chronometerField != null) {
                    Object ch = hooks.read(chronometerField,param.receiver());
                    if (ch instanceof Chronometer) chronometer = (Chronometer) ch;
                }
            } catch (Throwable ignored) {
            }
            if (panelCtx == null) panelCtx = application;
            Notification notification = recorderNotification;
            if (application == null || notification == null) return;

            if (chronometer != null) panelChronometer = chronometer;

            int state = (Integer) param.arguments()[0];
            long rawBase = (Long) param.arguments()[1];
            long nowElapsed = SystemClock.elapsedRealtime();
            long chronoBase = chronometer != null ? chronometer.getBase() : 0L;
            long base;
            if (chronoBase >= 1L && chronoBase <= nowElapsed) base = chronoBase;
            else if (rawBase >= 1L && rawBase <= nowElapsed) base = rawBase;
            else if (baseElapsedRealtime != null) base = baseElapsedRealtime;
            else base = nowElapsed;

            if (state == 2) {
                synchronized (ScreenRecorderHooks.class) {
                    if (baseElapsedRealtime == null) {
                        baseElapsedRealtime = base;
                        paused = false;
                        pauseStartMicros = 0L;
                        pauseStartElapsedRealtime = 0L;
                        accumulatedPauseMicros = 0L;
                        accumulatedPauseElapsed = 0L;
                        lastPtsByTrack.clear();
                    }
                }
                if (paused) {
                    if (chronometer != null) chronometer.setVisibility(android.view.View.GONE);
                    if (rootView != null) rootView.setVisibility(android.view.View.GONE);
                    return;
                }
                boolean shown = refreshIslandNotification(panelCtx, notification, base);
                int vis = shown ? android.view.View.GONE : android.view.View.VISIBLE;
                if (chronometer != null) chronometer.setVisibility(vis);
                if (rootView != null) rootView.setVisibility(vis);
                return;
            }
            if (chronometer != null) chronometer.setVisibility(android.view.View.VISIBLE);
            if (rootView != null) rootView.setVisibility(android.view.View.VISIBLE);
            clearIslandNotification(panelCtx, notification);
            clearRecordingState();
        }
    }

    private record RefreshState(Context context, Notification notification, long baseElapsed,long generation) {
    }

    private static final class RefreshTicker implements Runnable {
        @Override
        public void run() {
            RefreshState state = pendingRefreshState;
            if (state == null || state.generation!=recordingGeneration || state.notification!=recorderNotification) {
                refreshTicker = null;
                return;
            }
            if (!refreshIslandNotification(state.context, state.notification, state.baseElapsed))
                refreshTicker = null;
        }
    }
}
