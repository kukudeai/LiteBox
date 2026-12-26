package cn.lzlnb.litebox.api;

import android.app.*;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;

/** Native surfaces share a refined neutral + emerald palette. No host theme, stock alert buttons or stock toasts. */
public abstract class ModuleUi {
    protected ModuleUi() {}
    public static final int BACKGROUND = 0xfff5f7f9;
    public static final int SURFACE = 0xffffffff;
    public static final int SURFACE_SUBTLE = 0xfff1f4f7;
    public static final int INK = 0xff16202a;
    public static final int MUTED = 0xff64748b;
    public static final int ACCENT = 0xff0d8a78;
    public static final int ACCENT_SOFT = 0xffe8f5f2;
    public static final int BORDER = 0xffe4e9ef;
    public static final int DANGER = 0xffc94646;
    public static final int DANGER_SOFT = 0xfffdf0f0;
    public static final int SCRIM = 0x66101a26;


    public static int dp(Context context, float value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    public static Rect safeInsets(WindowInsets insets) {
        if (insets == null) return new Rect();
        if (Build.VERSION.SDK_INT >= 30) {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            return new Rect(safe.left, safe.top, safe.right, safe.bottom);
        }
        var safe = new Rect(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        var cutout = insets.getDisplayCutout();
        if (cutout != null) {
            safe.left = Math.max(safe.left, cutout.getSafeInsetLeft());
            safe.top = Math.max(safe.top, cutout.getSafeInsetTop());
            safe.right = Math.max(safe.right, cutout.getSafeInsetRight());
            safe.bottom = Math.max(safe.bottom, cutout.getSafeInsetBottom());
        }
        return safe;
    }

    public static LinearLayout boundedColumn(Context context, int maximumWidth) {
        var column = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    widthSpec = MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(widthSpec), dp(context, maximumWidth)), MeasureSpec.getMode(widthSpec));
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    public static GradientDrawable shape(Context context, int color, int radius) {
        var drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radius));
        return drawable;
    }

    public static GradientDrawable outlined(Context context, int fill, int stroke, int radius) {
        var drawable = shape(context, fill, radius);
        if (stroke != Color.TRANSPARENT) drawable.setStroke(Math.max(1, dp(context, 1)), stroke);
        return drawable;
    }

    public static GradientDrawable sheetShape(Context context, int fill, int radius, boolean bottomSheet) {
        var drawable = new GradientDrawable();
        drawable.setColor(fill);
        float r = dp(context, radius);
        if (bottomSheet) {
            drawable.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        } else {
            drawable.setCornerRadius(r);
            drawable.setStroke(Math.max(1, dp(context, 1)), BORDER);
        }
        return drawable;
    }

    public static Drawable ripple(Context context, int fill, int radius) {
        return ripple(context, fill, Color.TRANSPARENT, radius, 0x180d8a78);
    }

    public static Drawable ripple(Context context, int fill, int stroke, int radius, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), outlined(context, fill, stroke, radius), shape(context, Color.WHITE, radius));
    }

    public static View divider(Context context) {
        var line = new View(context);
        line.setBackgroundColor(BORDER);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return line;
    }

    public static View grabHandle(Context context) {
        var handle = new View(context);
        handle.setBackground(shape(context, 0xffcfd7e0, 2));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return handle;
    }

    public static TextView pill(Context context, String value, int background, int color) {
        var view = text(context, value, 11, color, true);
        view.setPadding(dp(context, 9), dp(context, 5), dp(context, 9), dp(context, 5));
        view.setBackground(shape(context, background, 8));
        return view;
    }

    public static TextView text(Context context, String value, int size, int color, boolean bold) {
        var view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setFontFeatureSettings("kern");
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        return view;
    }

    public static TextView button(Context context, String value, boolean primary, Runnable clicked) {
        var view = text(context, value, 14, primary ? Color.WHITE : INK, true);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 48));
        view.setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12));
        int[][] states = {new int[]{-android.R.attr.state_enabled}, new int[]{}};
        view.setTextColor(new ColorStateList(states, new int[]{primary ? 0xffeef6f4 : 0xff94a3b8, primary ? Color.WHITE : INK}));
        var backgrounds = new StateListDrawable();
        backgrounds.addState(states[0], outlined(context, primary ? 0xff94c5bc : 0xfff4f6f8, primary ? Color.TRANSPARENT : BORDER, 12));
        backgrounds.addState(states[1], outlined(context, primary ? ACCENT : SURFACE_SUBTLE, primary ? Color.TRANSPARENT : BORDER, 12));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33ffffff : 0x180d8a78), backgrounds, shape(context, Color.WHITE, 12)));
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> clicked.run());
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return view;
    }

    public static View closeButton(Context context, String description, Runnable clicked) {
        var button = new FrameLayout(context);
        button.setContentDescription(description);
        button.setClickable(true);
        button.setFocusable(true);
        button.setBackground(new InsetDrawable(ripple(context, SURFACE_SUBTLE, BORDER, 20, 0x180d8a78), dp(context, 5), dp(context, 5), dp(context, 5), dp(context, 5)));
        var icon = new View(context) {
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            {
                paint.setColor(MUTED);
                paint.setStrokeWidth(dp(context, 1.75f));
                paint.setStrokeCap(Paint.Cap.ROUND);
            }
            @Override protected void onDraw(Canvas canvas) {
                float a = getWidth() * .27f, b = getWidth() - a;
                canvas.drawLine(a, a, b, b, paint);
                canvas.drawLine(b, a, a, b, paint);
            }
        };
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(icon, new FrameLayout.LayoutParams(dp(context, 18), dp(context, 18), Gravity.CENTER));
        button.setOnClickListener(v -> clicked.run());
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return button;
    }

    public static void styleInput(EditText view) {
        var context = view.getContext();
        view.setTextColor(INK);
        view.setHintTextColor(0xff94a3b8);
        view.setTextSize(14);
        view.setMinHeight(dp(context, 48));
        view.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        var states = new StateListDrawable();
        var focused = shape(context, SURFACE, 12);
        focused.setStroke(Math.max(2, dp(context, 1.5f)), ACCENT);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, outlined(context, 0xfff7f9fb, BORDER, 12));
        view.setBackground(states);
    }

    public static LinearLayout card(Context context) {
        var card = boundedColumn(context, 520);
        card.setPadding(dp(context, 24), dp(context, 26), dp(context, 24), dp(context, 24));
        card.setBackground(outlined(context, SURFACE, BORDER, 24));
        return card;
    }

    public static void add(LinearLayout parent, View child, int top) {
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(parent.getContext(), top);
        parent.addView(child, params);
    }

    public static Dialog dialog(Activity activity) {
        var dialog = new Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return dialog;
    }

    public static void notice(Activity activity, String message, int duration) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            ui.post(() -> notice(activity, message, duration));
            return;
        }
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        var previous = notices.remove(activity);
        if (previous != null) previous.close();
        var hint = new Notice(activity, message, duration == 0 ? 1500 : 2600);
        notices.put(activity, hint);
        hint.move();
        if (notices.get(activity) == hint) ui.postDelayed(hint.expire, hint.lifetime);
    }

    private static final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.Map<Activity, Notice> notices = new java.util.WeakHashMap<>();
    private static final java.util.Map<Activity, java.util.List<java.lang.ref.WeakReference<View>>> noticeWindows = new java.util.WeakHashMap<>();
    private static final java.util.Map<Window, Boolean> observedWindows = new java.util.WeakHashMap<>();

    private static View noticeAnchor(Activity activity) {
        var windows = noticeWindows.get(activity);
        if (windows != null) {
            for (int i = windows.size() - 1; i >= 0; i--) {
                var view = windows.get(i).get();
                if (view == null || !view.isAttachedToWindow()) {
                    windows.remove(i);
                    continue;
                }
                return view;
            }
        }
        return activity.getWindow().getDecorView();
    }

    private static void moveNotice(Activity activity) {
        var hint = notices.get(activity);
        if (hint != null) hint.move();
    }

    private static void observeNoticeWindow(Dialog dialog) {
        var window = dialog.getWindow();
        if (window == null || observedWindows.put(window, Boolean.TRUE) != null) return;
        Context context = dialog.getContext();
        while (context instanceof android.content.ContextWrapper && !(context instanceof Activity)) {
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        if (!(context instanceof Activity)) return;
        var owner = new java.lang.ref.WeakReference<>((Activity) context);
        var decor = window.getDecorView();
        var observer = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) {
                var activity = owner.get();
                if (activity == null) return;
                var windows = noticeWindows.computeIfAbsent(activity, key -> new java.util.ArrayList<>());
                windows.removeIf(reference -> reference.get() == null || reference.get() == view);
                windows.add(new java.lang.ref.WeakReference<>(view));
                moveNotice(activity);
            }
            public void onViewDetachedFromWindow(View view) {
                var activity = owner.get();
                if (activity == null) return;
                var windows = noticeWindows.get(activity);
                if (windows != null) {
                    windows.removeIf(reference -> reference.get() == null || reference.get() == view);
                    if (windows.isEmpty()) noticeWindows.remove(activity);
                }
                ui.post(() -> {
                    var current = owner.get();
                    if (current != null) moveNotice(current);
                });
            }
        };
        decor.addOnAttachStateChangeListener(observer);
        if (decor.isAttachedToWindow()) observer.onViewAttachedToWindow(decor);
    }

    private static final class Notice {
        final java.lang.ref.WeakReference<Activity> owner;
        final String message;
        final int lifetime;
        final long deadline;
        final Runnable expire = this::close;
        java.lang.ref.WeakReference<View> anchor = new java.lang.ref.WeakReference<>(null);
        PopupWindow popup;

        Notice(Activity activity, String message, int lifetime) {
            owner = new java.lang.ref.WeakReference<>(activity);
            this.message = message;
            this.lifetime = lifetime;
            deadline = android.os.SystemClock.uptimeMillis() + lifetime;
        }

        void move() {
            var activity = owner.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed() || android.os.SystemClock.uptimeMillis() >= deadline) {
                close();
                return;
            }
            var target = noticeAnchor(activity);
            if (!target.isAttachedToWindow() || target.getWindowToken() == null) {
                close();
                return;
            }
            if (anchor.get() == target && popup != null && popup.isShowing()) return;
            dismissPopup();
            var label = text(activity, message, 13, Color.WHITE, false);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setMaxLines(3);
            label.setMaxWidth(dp(activity, 320));
            label.setPadding(dp(activity, 18), dp(activity, 12), dp(activity, 18), dp(activity, 12));
            label.setBackground(outlined(activity, 0xf018222e, 0x24ffffff, 24));
            popup = new PopupWindow(label, -2, -2, false);
            popup.setTouchable(false);
            popup.setOutsideTouchable(false);
            popup.setElevation(dp(activity, 8));
            popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            int bottom = dp(activity, 88);
            var insets = target.getRootWindowInsets();
            if (Build.VERSION.SDK_INT >= 30 && insets != null) {
                bottom += insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()).bottom;
            }
            try {
                popup.showAtLocation(target, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, bottom);
                anchor = new java.lang.ref.WeakReference<>(target);
            } catch (RuntimeException unavailable) {
                close();
            }
        }

        void dismissPopup() {
            if (popup != null) {
                try { popup.dismiss(); } catch (RuntimeException ignored) {}
                popup = null;
            }
            anchor.clear();
        }

        void close() {
            ui.removeCallbacks(expire);
            dismissPopup();
            var activity = owner.get();
            if (activity != null && notices.get(activity) == this) notices.remove(activity);
        }
    }

    public static void fullscreen(Dialog dialog) {
        fullscreen(dialog, BACKGROUND);
    }

    public static void fullscreen(Dialog dialog, int background) {
        fullscreen(dialog, background, () -> false);
    }

    public static void fullscreen(Dialog dialog, int background, java.util.function.BooleanSupplier navigationVisible) {
        Window window = dialog.getWindow();
        if (window == null) return;
        observeNoticeWindow(dialog);
        window.setBackgroundDrawable(new ColorDrawable(background));
        window.getDecorView().setPadding(0, 0, 0, 0);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        var attributes = window.getAttributes();
        attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        window.setAttributes(attributes);
        window.setLayout(-1, -1);
        window.setGravity(Gravity.FILL);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        applySystemBars(window, navigationVisible.getAsBoolean());
        window.getDecorView().getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused) applySystemBars(window, navigationVisible.getAsBoolean());
        });
    }

    public static void hideBars(Window window) {
        applySystemBars(window, false);
    }

    public static void applySystemBars(Window window, boolean navigationVisible) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            var controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(navigationVisible ? WindowInsets.Type.statusBars() : WindowInsets.Type.systemBars());
                if (navigationVisible) controller.show(WindowInsets.Type.navigationBars());
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            if (!navigationVisible) flags |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }
}
