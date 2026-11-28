package io.github.sharnavm.adaptivebars;

public final class BlurPolicyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 0.001f, actual + " != " + expected);
    }

    public static void main(String[] args) {
        for (String state : new String[]{"NONE", "INLINE_MINIMAL"}) {
            check(BlurPolicy.isBrowsePlayerState(state), "allow early browse callback: " + state);
            check(BlurPolicy.isMainPlayerIdle(state, false), "allow reported browse state: " + state);
            check(!BlurPolicy.isMainPlayerIdle(state, true),
                    "early non-idle event blocks before reported state changes: " + state);
        }
        for (String state : new String[]{"HIDDEN", "WATCH_WHILE_MAXIMIZED",
                "WATCH_WHILE_MINIMIZED", "WATCH_WHILE_FULLSCREEN",
                "WATCH_WHILE_SLIDING_MINIMIZED_MAXIMIZED",
                "WATCH_WHILE_SLIDING_MAXIMIZED_FULLSCREEN",
                "WATCH_WHILE_SLIDING_MINIMIZED_DISMISSED",
                "WATCH_WHILE_SLIDING_FULLSCREEN_DISMISSED",
                "WATCH_WHILE_PICTURE_IN_PICTURE", "VIRTUAL_REALITY_FULLSCREEN", "UNKNOWN", null}) {
            check(!BlurPolicy.isBrowsePlayerState(state), "block early callback: " + state);
            check(!BlurPolicy.isMainPlayerIdle(state, false),
                    "active, sliding or unknown player must block: " + state);
        }

        BlurPolicy p = new BlurPolicy();
        check(!p.allowBlur(), "startup must be opaque");
        near(p.opacity(0), 1f);
        p.observe(true, 0);
        check(p.needsFrame(0), "must schedule settle frames");
        // A feed preview starting during startup must not restart settling.
        p.observe(BlurPolicy.isMainPlayerIdle("INLINE_MINIMAL", false), 449);
        check(!p.allowBlur(), "must wait full idle interval");
        p.observe(true, 450);
        check(p.allowBlur(), "clear for 450ms");
        near(p.opacity(450), 1f);
        near(p.opacity(570), 0.5f);
        near(p.opacity(690), 0f);

        // Thumbnail playback switches NONE -> INLINE_MINIMAL -> NONE.
        // Test the exact early callback classification as well as the
        // reported state, not just synthetic idle observations.
        long time = 691;
        String previous = "NONE";
        for (String state : new String[]{"INLINE_MINIMAL", "NONE", "INLINE_MINIMAL"}) {
            boolean blocking = !BlurPolicy.isBrowsePlayerState(state);
            p.observe(BlurPolicy.isMainPlayerIdle(previous, blocking), time);
            p.observe(BlurPolicy.isMainPlayerIdle(state, blocking), time);
            check(p.allowBlur(), "feed-state change must not restart the cooldown");
            near(p.opacity(time), 0f);
            previous = state;
            time++;
        }

        // Closing the native blur gate must not wait for the animation.
        boolean opening = !BlurPolicy.isBrowsePlayerState("WATCH_WHILE_MAXIMIZED");
        p.observe(BlurPolicy.isMainPlayerIdle("INLINE_MINIMAL", opening), 700);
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
        p.observe(BlurPolicy.isMainPlayerIdle("INLINE_MINIMAL", false), 1800);
        check(p.allowBlur(), "cooldown finished");
        float before = p.opacity(1900);
        p.observe(false, 1900);
        check(!p.allowBlur(), "interrupt return-to-blur immediately");
        near(p.opacity(1900), before); // No opacity discontinuity on reversal.
        near(p.opacity(2060), 1f);
        System.out.println("BlurPolicy safety and animation tests passed.");
    }
}
