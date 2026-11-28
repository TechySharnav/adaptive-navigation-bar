package io.github.sharnavm.adaptivebars;

import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class AdaptiveNavigationBar {
    private static final String TAG = "AdaptiveNavBar";
    private static final String PATCHES = "app.morphe.extension.youtube.patches.";
    private static final String SHARED = "app.morphe.extension.youtube.shared.";
    private static final BlurPolicy POLICY = new BlurPolicy();
    private static volatile WeakReference<View> pivot = new WeakReference<>(null);
    private static volatile boolean unknownPlayer;
    private static volatile boolean bindingFailed;
    private static volatile Bindings bindings;

    private AdaptiveNavigationBar() {}

    public static boolean handlesRuntime() {
        return Build.VERSION.SDK_INT >= 31 && Build.VERSION.SDK_INT <= 33;
    }

    private static class Bindings {
        final Method included, glass, player, shorts;
        final Field style, pivotId;

        Bindings() throws ReflectiveOperationException {
            Class<?> nav = Class.forName(PATCHES + "NavigationBarPatch");
            included = nav.getDeclaredMethod("isPatchIncluded");
            included.setAccessible(true);
            style = nav.getDeclaredField("NAVIGATION_BAR_STYLE");
            style.setAccessible(true);
            pivotId = nav.getDeclaredField("PIVOT_BAR");
            pivotId.setAccessible(true);
            glass = Class.forName(PATCHES + "YouTubeGlassNavigationBar").getDeclaredMethod("isEnabled");
            glass.setAccessible(true);
            player = Class.forName(SHARED + "PlayerType").getDeclaredMethod("getCurrent");
            player.setAccessible(true);
            shorts = Class.forName(SHARED + "ShortsPlayerState").getDeclaredMethod("isOpen");
            shorts.setAccessible(true);
        }
    }

    private static Bindings bindings() {
        if (bindingFailed) return null;
        if (bindings != null) return bindings;
        synchronized (AdaptiveNavigationBar.class) {
            if (bindings != null) return bindings;
            try { return bindings = new Bindings(); }
            catch (ReflectiveOperationException | LinkageError e) { fail(e); return null; }
        }
    }

    private static void fail(Throwable cause) {
        if (!bindingFailed) Log.w(TAG, "Adaptive blur disabled: upstream hook changed", cause);
        bindingFailed = true;
        POLICY.observe(false, SystemClock.uptimeMillis());
    }

    private static boolean selected() {
        if (!handlesRuntime()) return false;
        Bindings b = bindings();
        if (b == null) return false;
        try {
            Object selected = b.style.get(null);
            return Boolean.TRUE.equals(b.included.invoke(null))
                    && selected instanceof Enum
                    && "TRANSLUCENT".equals(((Enum<?>) selected).name());
        } catch (ReflectiveOperationException | LinkageError e) { fail(e); return false; }
    }

    private static boolean glassEnabled() {
        Bindings b = bindings();
        if (b == null) return false;
        try { return Boolean.TRUE.equals(b.glass.invoke(null)); }
        catch (ReflectiveOperationException | LinkageError e) { fail(e); return false; }
    }

    /** NONE includes Shorts; never treat HIDDEN, inline, paused, or sliding as safe. */
    private static boolean playerIdle() {
        Bindings b = bindings();
        if (b == null || unknownPlayer) return false;
        try {
            Object type = b.player.invoke(null);
            return type instanceof Enum && "NONE".equals(((Enum<?>) type).name())
                    && Boolean.FALSE.equals(b.shorts.invoke(null));
        } catch (ReflectiveOperationException | LinkageError e) { fail(e); return false; }
    }

    /** Invoked before Morphe updates PlayerType, closing the gate on opening/sliding. */
    public static void playerChanging(String state) {
        if (!handlesRuntime()) return;
        unknownPlayer = !"NONE".equals(state);
        if (unknownPlayer) POLICY.observe(false, SystemClock.uptimeMillis());
        View bar = pivot.get();
        if (bar != null) bar.postInvalidateOnAnimation();
    }

    /** The gate is queried in YouTube's native blur-drawing method. */
    public static boolean allowLegacyBlur(boolean hardwareAccelerated) {
        if (!hardwareAccelerated) return false;
        if (Looper.myLooper() != Looper.getMainLooper() || !selected() || !playerIdle()) {
            POLICY.observe(false, SystemClock.uptimeMillis());
            return false;
        }
        View bar = pivot.get();
        if (bar == null || !bar.isAttachedToWindow() || !bar.isShown() || !bar.isHardwareAccelerated()
                || hasLiveSurface(bar.getRootView())) {
            POLICY.observe(false, SystemClock.uptimeMillis());
            return false;
        }
        return POLICY.allowBlur();
    }

    /** Called from the bottom bar container hook, including activity recreation. */
    public static void registerContainer(View container) {
        if (!handlesRuntime() || container == null || !selected()) return;
        Bindings b = bindings();
        if (b == null) return;
        try {
            int id = b.pivotId.getInt(null);
            if (id != 0) {
                View bar = container.findViewById(id);
                if (bar != null) registerPivot(bar);
                else container.post(() -> {
                    View delayed = container.findViewById(id);
                    if (delayed != null) registerPivot(delayed);
                });
            }
        } catch (ReflectiveOperationException | LinkageError e) { fail(e); }
    }

    public static void registerPivot(View bar) {
        if (!handlesRuntime() || bar == null || !selected()) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            bar.post(() -> registerPivot(bar));
            return;
        }
        if (pivot.get() == bar) return;
        POLICY.observe(false, SystemClock.uptimeMillis());
        pivot = new WeakReference<>(bar);
        final ViewTreeObserver.OnPreDrawListener listener = () -> {
            if (pivot.get() != bar || !bar.isAttachedToWindow()) return true;
            long now = SystemClock.uptimeMillis();
            boolean safe = bar.isShown() && bar.isHardwareAccelerated() && playerIdle() && !hasLiveSurface(bar.getRootView());
            POLICY.observe(safe, now);
            // The glass drawable receives its own wrapped native background via wrapGlassBackground().
            if (!glassEnabled() && bar.getWidth() >= bar.getHeight()) {
                Drawable original = bar.getBackground();
                if (!(original instanceof AdaptiveBackground)) {
                    int left = bar.getPaddingLeft(), top = bar.getPaddingTop();
                    int right = bar.getPaddingRight(), bottom = bar.getPaddingBottom();
                    AdaptiveBackground wrapper = new AdaptiveBackground(original, bar);
                    bar.setBackground(wrapper);
                    wrapper.activate();
                    bar.setPadding(left, top, right, bottom);
                }
            }
            if (POLICY.needsFrame(now)) bar.postInvalidateOnAnimation();
            return true;
        };
        if (bar.isAttachedToWindow()) bar.getViewTreeObserver().addOnPreDrawListener(listener);
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                POLICY.observe(false, SystemClock.uptimeMillis());
                if (pivot.get() == v) v.getViewTreeObserver().addOnPreDrawListener(listener);
            }
            @Override public void onViewDetachedFromWindow(View v) {
                if (v.getViewTreeObserver().isAlive()) v.getViewTreeObserver().removeOnPreDrawListener(listener);
                if (pivot.get() == v) POLICY.observe(false, SystemClock.uptimeMillis());
            }
        });
        bar.postInvalidateOnAnimation();
    }

    /** Never redraw an attached live video surface in a second rendering pass. */
    private static boolean hasLiveSurface(View node) {
        if (node instanceof SurfaceView && node.isAttachedToWindow()) {
            SurfaceView surface = (SurfaceView) node;
            android.view.Surface target = surface.getHolder().getSurface();
            if (target != null && target.isValid()) return true;
        }
        if (node instanceof TextureView && node.isAttachedToWindow()
                && ((TextureView) node).isAvailable()) return true;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasLiveSurface(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    /** Preserves the native drawable within Morphe's existing rounded capsule clip. */
    public static Drawable wrapGlassBackground(Drawable original) {
        if (original == null || original instanceof AdaptiveBackground || !selected()) return original;
        AdaptiveBackground wrapper = new AdaptiveBackground(original, pivot.get());
        wrapper.activate();
        return wrapper;
    }

    private static int themeColor(View owner) {
        if (owner == null) return Color.BLACK;
        TypedValue v = new TypedValue();
        if (owner.getContext().getTheme().resolveAttribute(android.R.attr.colorBackground, v, true)
                && v.type >= TypedValue.TYPE_FIRST_COLOR_INT && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            return v.data | 0xff000000;
        }
        int night = owner.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES ? 0xff101010 : Color.WHITE;
    }

    /** Background only: existing icon states, padding, and glass decorations are untouched. */
    private static final class AdaptiveBackground extends Drawable implements Drawable.Callback {
        private final Drawable original;
        private final WeakReference<View> owner;
        private final Paint paint = new Paint();
        private int drawableAlpha = 255;

        AdaptiveBackground(Drawable original, View view) {
            this.original = original;
            owner = new WeakReference<>(view);
        }

        void activate() {
            if (original != null) {
                original.setCallback(this);
                original.setBounds(getBounds());
            }
        }

        @Override public void draw(Canvas canvas) {
            long now = SystemClock.uptimeMillis();
            // A late or unknown state also fails closed even between pre-draw callbacks.
            if (!playerIdle()) POLICY.observe(false, now);
            float opacity = POLICY.opacity(now);
            if (original != null && opacity < 1f) original.draw(canvas);
            View view = owner.get();
            if (view == null) view = pivot.get();
            paint.setColor(themeColor(view));
            paint.setAlpha(Math.round(opacity * drawableAlpha));
            if (paint.getAlpha() != 0) canvas.drawRect(getBounds(), paint);
            if (POLICY.needsFrame(now)) {
                invalidateSelf();
                if (view != null) view.postInvalidateOnAnimation();
            }
        }

        @Override protected void onBoundsChange(Rect bounds) {
            if (original != null) original.setBounds(bounds);
        }
        @Override protected boolean onStateChange(int[] state) {
            return original != null && original.setState(state);
        }
        @Override protected boolean onLevelChange(int level) {
            return original != null && original.setLevel(level);
        }
        @Override public boolean isStateful() { return original != null && original.isStateful(); }
        @Override public boolean getPadding(Rect padding) { return original != null && original.getPadding(padding); }
        @Override public int getIntrinsicWidth() { return original == null ? -1 : original.getIntrinsicWidth(); }
        @Override public int getIntrinsicHeight() { return original == null ? -1 : original.getIntrinsicHeight(); }
        @Override public void setAlpha(int alpha) {
            drawableAlpha = alpha;
            if (original != null) original.setAlpha(alpha);
            invalidateSelf();
        }
        @Override public void setColorFilter(ColorFilter filter) {
            if (original != null) original.setColorFilter(filter);
            paint.setColorFilter(filter);
            invalidateSelf();
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void invalidateDrawable(Drawable who) { invalidateSelf(); }
        @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
        @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
    }
}
