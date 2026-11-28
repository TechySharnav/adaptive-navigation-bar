package io.github.sharnavm.adaptivebars;

public final class BlurPolicyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 0.001f, actual + " != " + expected);
    }

    public static void main(String[] args) {
        check(BlurPolicy.isMainPlayerIdle("NONE", false),
                "browsing, including inline thumbnail playback, is eligible");
        check(!BlurPolicy.isMainPlayerIdle("NONE", true),
                "early non-idle event blocks even before reported state changes");
        for (String state : new String[]{"HIDDEN", "WATCH_WHILE_MAXIMIZED",
                "WATCH_WHILE_MINIMIZED", "WATCH_WHILE_FULLSCREEN",
                "WATCH_WHILE_SLIDING_MINIMIZED_MAXIMIZED", "UNKNOWN", null}) {
            check(!BlurPolicy.isMainPlayerIdle(state, false),
                    "active, sliding or unknown player must block: " + state);
        }

        BlurPolicy p = new BlurPolicy();
        check(!p.allowBlur(), "startup must be opaque");
        near(p.opacity(0), 1f);
        p.observe(true, 0);
        check(p.needsFrame(0), "must schedule settle frames");
        p.observe(true, 449);
        check(!p.allowBlur(), "must wait full idle interval");
        p.observe(true, 450);
        check(p.allowBlur(), "clear for 450ms");
        near(p.opacity(450), 1f);
        near(p.opacity(570), 0.5f);
        near(p.opacity(690), 0f);

        // Thumbnail previews start and stop while the main player stays NONE.
        // The idle classification is independent of view/surface lifecycle.
        for (long time : new long[]{691, 692, 699}) {
            p.observe(BlurPolicy.isMainPlayerIdle("NONE", false), time);
            check(p.allowBlur(), "thumbnail activity must not restart the cooldown");
            near(p.opacity(time), 0f);
        }

        // Closing the native blur gate must not wait for the animation.
        p.observe(BlurPolicy.isMainPlayerIdle("NONE", true), 700);
        check(!p.allowBlur(), "unsafe state immediately closes gate");
        near(p.opacity(700), 0f);
        near(p.opacity(780), 0.5f);
        near(p.opacity(860), 1f);
        p.observe(BlurPolicy.isMainPlayerIdle("WATCH_WHILE_MINIMIZED", false), 861);
        check(!p.allowBlur(), "active miniplayer remains opaque");
        check(!p.needsFrame(860), "stable opaque state");

        // Unsafe observations restart the settling interval.
        p.observe(true, 900);
        p.observe(false, 1349);
        p.observe(true, 1350);
        p.observe(true, 1799);
        check(!p.allowBlur(), "cooldown must restart");
        p.observe(true, 1800);
        check(p.allowBlur(), "cooldown finished");
        float before = p.opacity(1900);
        p.observe(false, 1900);
        check(!p.allowBlur(), "interrupt return-to-blur immediately");
        near(p.opacity(1900), before); // No opacity discontinuity on reversal.
        near(p.opacity(2060), 1f);
        System.out.println("BlurPolicy safety and animation tests passed.");
    }
}
