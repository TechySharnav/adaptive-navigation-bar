package io.github.sharnavm.adaptivebars;

import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

public final class AdaptiveNavigationBar {
    private static final String TAG = "AdaptiveNavBar";
    private static final String PATCHES = "app.morphe.extension.youtube.patches.";
    private static final String SHARED = "app.morphe.extension.youtube.shared.";
    private static final BlurPolicy POLICY = new BlurPolicy();
    private static volatile WeakReference<View> pivot = new WeakReference<>(null);
    private static volatile boolean pendingNonIdlePlayer;
    private static volatile String lastPlayerEvent = "";
    private static volatile boolean bindingFailed;
    private static volatile Bindings bindings;
    // Only capsules explicitly seen at the YouTube navigation bar call site.
    // The shared glass drawable is also used by the miniplayer.
    private static final WeakHashMap<Object, String> NAV_CAPSULES = new WeakHashMap<>();
    private static final Paint GLASS_FALLBACK_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static Field capsulePathField, capsuleViewField;
    private static boolean loggedSoftwareGate, loggedWorkerGate;
    // The v2.5.0 capture override is entered only on the UI thread. Suppress
    // recursive native blur queries without changing the browsing state.
    private static boolean drawingBrowseSource;
    private static boolean browseCaptureFailed;
    private static Method appBackgroundColor;
    private static boolean themeLookupDone;
    private static String lastReason = "";
    private static String lastGate = "";
    private static int lastThemeColor;
    private static boolean loggedThemeColor;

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

    /** Scope the bytecode overrides to the original adaptive style and APIs. */
    public static boolean usesAdaptivePolicy() {
        return selected();
    }

    private static boolean glassEnabled() {
        Bindings b = bindings();
        if (b == null) return false;
        try { return Boolean.TRUE.equals(b.glass.invoke(null)); }
        catch (ReflectiveOperationException | LinkageError e) { fail(e); return false; }
    }

    /** Feed playback (INLINE_MINIMAL) is allowed; watch-player transitions are not. */
    private static String playerBlockReason() {
        Bindings b = bindings();
        if (b == null) return "upstream binding unavailable";
        try {
            Object type = b.player.invoke(null);
            if (!(type instanceof Enum)) return "unknown player state";
            String name = ((Enum<?>) type).name();
            if (!BlurPolicy.isMainPlayerIdle(name, pendingNonIdlePlayer)) {
                return "player=" + name + (pendingNonIdlePlayer ? " (non-idle transition/state)" : "");
            }
            if (!Boolean.FALSE.equals(b.shorts.invoke(null))) return "Shorts open/unknown";
            return null;
        } catch (ReflectiveOperationException | LinkageError e) { fail(e); return "player binding failed"; }
    }

    private static String blockReason(View bar) {
        if (!selected()) return "adaptive style not selected";
        if (browseCaptureFailed) return "live browse capture failed";
        String playerReason = playerBlockReason();
        if (playerReason != null) return playerReason;
        if (bar == null) return "pivot not registered";
        if (!bar.isAttachedToWindow() || !bar.isShown()) return "pivot not visible";
        if (!bar.isHardwareAccelerated()) return "pivot not hardware accelerated";
        // A live SurfaceView/TextureView is not itself a main-player signal.
        // Feed previews may report PlayerType.INLINE_MINIMAL or NONE.
        // Keep the main player and Shorts guards, including the early hook
        // for opening/sliding, but never scan or block thumbnail surfaces.
        return null;
    }

    private static void observe(View bar, long now) {
        String reason = blockReason(bar);
        POLICY.observe(reason == null, now);
        String status = reason == null
                ? (POLICY.allowBlur() ? "blur allowed" : "waiting for idle settle")
                : "opaque: " + reason;
        if (!status.equals(lastReason)) {
            lastReason = status;
            Log.i(TAG, status);
        }
    }

    /** Invoked before Morphe updates PlayerType, closing the gate on opening/sliding. */
    public static void playerChanging(String state) {
        if (!handlesRuntime()) return;
        // Use exactly the same allowlist as the reported-state check: the
        // early callback must not disable blur on NONE <-> INLINE_MINIMAL.
        boolean blocking = !BlurPolicy.isBrowsePlayerState(state);
        pendingNonIdlePlayer = blocking;
        if (blocking) POLICY.observe(false, SystemClock.uptimeMillis());
        String event = String.valueOf(state);
        if (!event.equals(lastPlayerEvent)) {
            lastPlayerEvent = event;
            Log.i(TAG, "Player state: " + event + (blocking ? " (blocks blur)" : " (browse)"));
        }
        View bar = pivot.get();
        if (bar != null) bar.postInvalidateOnAnimation();
    }

    /** The gate is queried in YouTube's native blur-drawing method. */
    public static boolean allowLegacyBlur(boolean hardwareAccelerated) {
        // A software or worker-thread query cannot authorize native blur, but
        // also must not continuously reset the UI thread's idle cooldown.
        if (!hardwareAccelerated) {
            if (!loggedSoftwareGate) {
                loggedSoftwareGate = true;
                Log.i(TAG, "Native blur queried on software canvas; denied");
            }
            return false;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!loggedWorkerGate) {
                loggedWorkerGate = true;
                Log.i(TAG, "Native blur queried off main thread; denied");
            }
            return false;
        }
        if (drawingBrowseSource) return false;
        View bar = pivot.get();
        long now = SystemClock.uptimeMillis();
        observe(bar, now);
        boolean allowed = POLICY.allowBlur();
        String gate = allowed ? "native blur gate: ON" : "native blur gate: OFF";
        if (!gate.equals(lastGate)) {
            lastGate = gate;
            Log.i(TAG, gate);
        }
        if (bar != null && POLICY.needsFrame(now)) bar.postInvalidateOnAnimation();
        return allowed;
    }

    /**
     * v2.5.0 only: retain the original live native View.draw() source that
     * v1.0.2 used while browsing. The injection checks GlassBackdrop.isRecording
     * before calling us. Recheck the UI/player policy immediately before drawing
     * and suppress re-entry; never capture a main player or a transition.
     */
    public static void drawBrowseBlurSource(View source, Canvas canvas) {
        if (source == null || canvas == null || !allowLegacyBlur(canvas.isHardwareAccelerated())) return;
        drawingBrowseSource = true;
        try {
            source.draw(canvas);
        } catch (RuntimeException ex) {
            // If the original renderer is incompatible on this device, fail
            // closed until the app restarts, rather than repeatedly recapturing.
            browseCaptureFailed = true;
            POLICY.observe(false, SystemClock.uptimeMillis());
            View bar = pivot.get();
            if (bar != null) bar.postInvalidateOnAnimation();
            Log.w(TAG, "Live browse blur capture failed; using opaque fallback", ex);
        } finally {
            drawingBrowseSource = false;
        }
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
        Log.i(TAG, "Registered navigation pivot id=" + bar.getId());
        final ViewTreeObserver.OnPreDrawListener listener = () -> {
            if (pivot.get() != bar || !bar.isAttachedToWindow()) return true;
            long now = SystemClock.uptimeMillis();
            observe(bar, now);
            // Glass opacity is applied by the capsule's dedicated paint hook.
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

    /**
     * Called at the official navigation capsule's setAppBackground call site.
     * Preserve the exact native drawable, including null and opaque colours:
     * Morphe itself decides whether its native background can be drawn.
     */
    public static void registerGlassBackground(Object capsule, Drawable original) {
        if (capsule == null || !selected()) return;
        // Even a null drawable is useful information: the glass host may be
        // drawing a backdrop instead of using YouTube's native blur drawable.
        String type = original == null ? "null" : original.getClass().getName()
                + " (opacity=" + original.getOpacity() + ")";
        synchronized (NAV_CAPSULES) {
            if (!type.equals(NAV_CAPSULES.put(capsule, type))) {
                Log.i(TAG, "Navigation glass native background: " + type);
            }
        }
    }

    /**
     * Run AFTER the upstream fill and sheen, BEFORE the selected-tab indicator
     * and rim. This also works when DARK_PLAYER bypasses the native drawable or
     * when upstream rejects a solid background. No other capsule is changed.
     */
    public static void drawGlassFallback(Object capsule, Canvas canvas) {
        if (!handlesRuntime()) return;
        synchronized (NAV_CAPSULES) {
            if (!NAV_CAPSULES.containsKey(capsule)) return;
        }
        if (!selected()) return;
        long now = SystemClock.uptimeMillis();
        try {
            if (capsuleViewField == null) {
                capsuleViewField = capsule.getClass().getDeclaredField("view");
                capsuleViewField.setAccessible(true);
            }
            View owner = (View) capsuleViewField.get(capsule);
            // Do not style the vertical landscape navigation rail.
            if (owner == null || owner.getWidth() < owner.getHeight()) return;
            View bar = pivot.get();
            if (bar == null || !bar.isAttachedToWindow()) {
                registerPivot(owner);
                bar = pivot.get();
            }
            observe(bar, now);
            float opacity = POLICY.opacity(now);
            if (opacity > 0f) {
                if (capsulePathField == null) {
                    capsulePathField = capsule.getClass().getDeclaredField("capsulePath");
                    capsulePathField.setAccessible(true);
                }
                Path path = (Path) capsulePathField.get(capsule);
                GLASS_FALLBACK_PAINT.setColor(themeColor(bar));
                GLASS_FALLBACK_PAINT.setAlpha(Math.round(opacity * 255));
                canvas.drawPath(path, GLASS_FALLBACK_PAINT);
            }
            if (POLICY.needsFrame(now)) {
                owner.postInvalidateOnAnimation();
                if (bar != null && bar != owner) bar.postInvalidateOnAnimation();
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            fail(e);
        }
    }

    private static int themeColor(View owner) {
        // The same themed app background used by Morphe's OpaqueSystemBars.
        if (!themeLookupDone) {
            themeLookupDone = true;
            try {
                appBackgroundColor = Class.forName("app.morphe.extension.shared.theme.ThemeUtils")
                        .getDeclaredMethod("getAppBackgroundColor");
                appBackgroundColor.setAccessible(true);
            } catch (ReflectiveOperationException | LinkageError e) {
                Log.w(TAG, "ThemeUtils unavailable; using activity theme", e);
            }
        }
        if (appBackgroundColor != null) {
            try {
                Object value = appBackgroundColor.invoke(null);
                if (value instanceof Integer) return logThemeColor(((Integer) value) | 0xff000000);
            } catch (ReflectiveOperationException | LinkageError e) {
                Log.w(TAG, "ThemeUtils failed; using activity theme", e);
                appBackgroundColor = null;
            }
        }
        if (owner == null) return logThemeColor(Color.BLACK);
        TypedValue v = new TypedValue();
        if (owner.getContext().getTheme().resolveAttribute(android.R.attr.colorBackground, v, true)
                && v.type >= TypedValue.TYPE_FIRST_COLOR_INT && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            return logThemeColor(v.data | 0xff000000);
        }
        int night = owner.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return logThemeColor(night == Configuration.UI_MODE_NIGHT_YES ? 0xff0f0f0f : Color.WHITE);
    }

    private static int logThemeColor(int color) {
        if (!loggedThemeColor || color != lastThemeColor) {
            loggedThemeColor = true;
            lastThemeColor = color;
            Log.i(TAG, "Opaque background: #" + Integer.toHexString(color));
        }
        return color;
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
            View view = owner.get();
            if (view == null) view = pivot.get();
            observe(view, now);
            float opacity = POLICY.opacity(now);
            if (original != null && opacity < 1f) original.draw(canvas);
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
