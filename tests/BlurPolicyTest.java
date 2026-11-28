package io.github.sharnavm.adaptivebars;

public final class BlurPolicyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 0.001f, actual + " != " + expected);
    }

    public static void main(String[] args) {
        check(BlurPolicy.blocksBlurForSurface(true, true, true, true),
                "visible live surface must block");
        check(!BlurPolicy.blocksBlurForSurface(true, false, true, true),
                "retained but hidden surface must not block");
        check(!BlurPolicy.blocksBlurForSurface(true, true, false, true),
                "offscreen / zero-area surface must not block");
        check(!BlurPolicy.blocksBlurForSurface(false, true, true, true),
                "detached surface cannot block");
        check(!BlurPolicy.blocksBlurForSurface(true, true, true, false),
                "released surface cannot block");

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

        // Closing the native blur gate must not wait for the animation.
        p.observe(false, 700);
        check(!p.allowBlur(), "unsafe state immediately closes gate");
        near(p.opacity(700), 0f);
        near(p.opacity(780), 0.5f);
        near(p.opacity(860), 1f);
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
