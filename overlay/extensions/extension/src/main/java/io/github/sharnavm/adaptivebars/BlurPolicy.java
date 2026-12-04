package io.github.sharnavm.adaptivebars;

/** State and animation policy, independent of Android. All times use monotonic milliseconds. */
public final class BlurPolicy {
    public static final long IDLE_SETTLE_MS = 450;
    public static final long TO_OPAQUE_MS = 160;
    public static final long TO_BLUR_MS = 240;
    private boolean blur;
    private long idleSince = -1;
    private float from = 1f, to = 1f;
    private long changedAt, duration = 1;

    /** Morphe v2.4.0/v2.5.0: INLINE_MINIMAL is playback in the Home feed. */
    public static boolean isBrowsePlayerState(String playerType) {
        return "NONE".equals(playerType) || "INLINE_MINIMAL".equals(playerType);
    }

    /** Allow browsing and feed previews, but not an opening or active watch player. */
    public static boolean isMainPlayerIdle(String playerType, boolean pendingNonIdlePlayer) {
        return !pendingNonIdlePlayer && isBrowsePlayerState(playerType);
    }

    public synchronized void observe(boolean safe, long now) {
        if (!safe) {
            idleSince = -1;
            if (blur) {
                blur = false;
                animate(1f, now, TO_OPAQUE_MS);
            }
            return;
        }
        if (idleSince < 0) idleSince = now;
        if (!blur && now - idleSince >= IDLE_SETTLE_MS) {
            blur = true;
            animate(0f, now, TO_BLUR_MS);
        }
    }

    private void animate(float target, long now, long ms) {
        from = opacity(now);
        to = target;
        changedAt = now;
        duration = ms;
    }

    public synchronized boolean allowBlur() { return blur; }

    public synchronized float opacity(long now) {
        float t = Math.max(0f, Math.min(1f, (float)(now - changedAt) / duration));
        float eased = t * t * (3f - 2f * t);
        return from + (to - from) * eased;
    }

    public synchronized boolean needsFrame(long now) {
        return (!blur && idleSince >= 0) || (from != to && now - changedAt < duration);
    }
}
