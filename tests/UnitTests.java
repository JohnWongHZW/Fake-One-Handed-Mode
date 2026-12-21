package com.johnwong.onehandedmode;

/** Host-side pure JVM unit tests executed automatically during build.py. */
public final class UnitTests {
    static class BaseContainer {
        Object getParent() { return "base"; }
    }

    static class SubContainer extends BaseContainer {
        @Override String getParent() { return "sub"; }
    }

    static class Overloaded {
        String pick(int x) { return "int:" + x; }
        String pick(String s) { return "str:" + s; }
    }

    public static void main(String[] args) {
        testGeometry();
        testReflectBridgeDedup();
        testScaleMemory();
        System.out.println("All host unit tests PASSED (Geometry + Reflect + ScaleMemory).");
    }

    private static void testGeometry() {
        for (int p = Protocol.MIN_PERCENT; p <= Protocol.MAX_PERCENT; p++) {
            float s = Geometry.percentScale(p);
            assertTrue(Math.abs(s - p / 100f) < 1e-6f, "percentScale mismatch");
            int[] leftFrame = Geometry.handFrame(1200, 2608, s, true);
            int[] rightFrame = Geometry.handFrame(1200, 2608, s, false);
            assertTrue(leftFrame[0] == 0 && leftFrame[3] == 2608, "left anchor invalid");
            assertTrue(rightFrame[2] == 1200 && rightFrame[3] == 2608, "right anchor invalid");
            assertTrue((leftFrame[2] - leftFrame[0]) == (rightFrame[2] - rightFrame[0]), "width mismatch");
        }
        expectThrows(() -> Geometry.percentScale(39));
        expectThrows(() -> Geometry.percentScale(86));
        assertTrue(Geometry.clampPercent(20) == Protocol.MIN_PERCENT, "clamp low");
        assertTrue(Geometry.clampPercent(95) == Protocol.MAX_PERCENT, "clamp high");
        assertTrue(Geometry.circularEaseOut(0f) == 0f && Geometry.circularEaseOut(1f) == 1f, "ease bounds");

        float lbwScale = Geometry.lubenweiScale(1200, 2608);
        assertTrue(Math.abs(lbwScale - (1200f / 2608f)) < 1e-5f, "lubenweiScale K90PM mismatch");
        assertTrue(Math.round(lbwScale * 1200f) <= 2608 / 3, "lubenwei viewport must fit inside left third");

        // Verify exact forward/inverse roundtrip across multiple screen geometries (K90PM + standard 16:9 / 20:9)
        int[][] screens = {{1200, 2608}, {1080, 2400}, {1080, 1920}, {1440, 3200}};
        for (int[] sc : screens) {
            float[] fwd = Geometry.lubenweiForwardMatrixValues(sc[0], sc[1]);
            float[] inv = Geometry.lubenweiInverseMatrixValues(sc[0], sc[1]);
            // Top-right corner (Control Center): logical (0.85*w, 10)
            float u0 = sc[0] * 0.85f;
            float v0 = 10f;
            float px = fwd[0] * u0 + fwd[1] * v0 + fwd[2];
            float py = fwd[3] * u0 + fwd[4] * v0 + fwd[5];
            float u1 = inv[0] * px + inv[1] * py + inv[2];
            float v1 = inv[3] * px + inv[4] * py + inv[5];
            assertTrue(Math.abs(u1 - u0) < 1e-3f && Math.abs(v1 - v0) < 1e-3f, "lubenwei matrix roundtrip failed");
            // Dragging down in logical space (v increases) must decrease physical X while keeping physical Y constant
            float px2 = fwd[0] * u0 + fwd[1] * (v0 + 600f) + fwd[2];
            float py2 = fwd[3] * u0 + fwd[4] * (v0 + 600f) + fwd[5];
            assertTrue(px2 < px && Math.abs(py2 - py) < 1e-3f, "lubenwei downward drag axis mismatch");
        }

        // Verify exact forward/inverse roundtrip for proportional One-Handed Mode across scales & both sides
        int[] testScales = {40, 60, 80};
        for (int pct : testScales) {
            float sc = pct / 100f;
            float top = Math.round(2608f * (1f - sc));
            float effScale = 1f - top / 2608f;
            for (float anchor : new float[] {0f, 1f}) {
                float left = 1200f * (1f - effScale) * anchor;
                float[] fwd = Geometry.oneHandedForwardMatrixValues(effScale, left, top);
                float[] inv = Geometry.oneHandedInverseMatrixValues(effScale, left, top);
                // Shrunk viewport right-side status bar pull (logical u = 967 -> Control Center)
                float u0 = 967f;
                float v0 = 24f;
                float px = fwd[0] * u0 + fwd[1] * v0 + fwd[2];
                float py = fwd[3] * u0 + fwd[4] * v0 + fwd[5];
                float u1 = inv[0] * px + inv[1] * py + inv[2];
                float v1 = inv[3] * px + inv[4] * py + inv[5];
                assertTrue(Math.abs(u1 - u0) < 1e-3f && Math.abs(v1 - v0) < 1e-3f, "one-handed matrix roundtrip failed");
            }
        }
        // Regression check: Left 60% physical x=580 must map to logical u > 600 (Control Center side)
        float top60 = Math.round(2608f * 0.40f);
        float eff60 = 1f - top60 / 2608f;
        float[] invLeft60 = Geometry.oneHandedInverseMatrixValues(eff60, 0f, top60);
        assertTrue(invLeft60[0] * 580f + invLeft60[2] > 900f, "Left 60% x=580 must map to right half (Control Center)");
        // Regression check: Right 60% physical x=630 must map to logical u < 600 (Notification Shade side)
        float[] invRight60 = Geometry.oneHandedInverseMatrixValues(eff60, 1200f * (1f - eff60), top60);
        assertTrue(invRight60[0] * 630f + invRight60[2] < 300f, "Right 60% x=630 must map to left half (Notification Shade)");
    }

    private static void testReflectBridgeDedup() {
        SubContainer sub = new SubContainer();
        Object res = Reflect.callMethod(sub, "getParent");
        assertTrue("sub".equals(res), "covariant bridge dedup failed: " + res);

        Overloaded ov = new Overloaded();
        assertTrue("int:42".equals(Reflect.callMethod(ov, "pick", 42)), "int overload failed");
        assertTrue("str:ok".equals(Reflect.callMethod(ov, "pick", "ok")), "string overload failed");
    }

    private static void testScaleMemory() {
        ScaleMemory.Selection init = new ScaleMemory.Selection(65, "init", new ScaleMemory.WriteStamp(1, 100L));
        ScaleMemory mem = new ScaleMemory(init, "sess1");
        assertTrue(Math.abs(mem.getScale() - 0.65f) < 1e-5f, "initial scale");

        // User selects 70% preset with valid stamp -> MUST apply
        ScaleMemory.Selection preset70 = new ScaleMemory.Selection(70, "preset-70", new ScaleMemory.WriteStamp(1, 150L));
        assertTrue(mem.synchronize(preset70, false), "preset 70% must apply");
        assertTrue(Math.abs(mem.getScale() - 0.70f) < 1e-5f, "scale should be 70%");

        // Unstamped/empty preference read (boot=-1, percent=65) arrives -> MUST NOT clobber 70%
        ScaleMemory.Selection unstampedDefault = new ScaleMemory.Selection(65, "", new ScaleMemory.WriteStamp(-1, 0L));
        assertTrue(!mem.synchronize(unstampedDefault, false), "unstamped default must NOT revert 70% back to 65%");
        assertTrue(Math.abs(mem.getScale() - 0.70f) < 1e-5f, "scale must remain 70%");

        // Live drag finishes at 75%
        ScaleMemory.SaveResult drag1 = mem.finishDrag(75, new ScaleMemory.WriteStamp(1, 200L));
        assertTrue(drag1.percent == 75 && Math.abs(mem.getScale() - 0.75f) < 1e-5f, "drag1");

        // Second drag finishes at 55% before first drag broadcast arrives
        ScaleMemory.SaveResult drag2 = mem.finishDrag(55, new ScaleMemory.WriteStamp(1, 300L));
        assertTrue(drag2.percent == 55, "drag2");

        // Delayed older drag1 write arrives -> MUST be ignored
        ScaleMemory.Selection stale = new ScaleMemory.Selection(drag1.percent, drag1.changeId, drag1.stamp);
        assertTrue(!mem.synchronize(stale, false), "stale drag must not overwrite newer drag");
        assertTrue(Math.abs(mem.getScale() - 0.55f) < 1e-5f, "scale should stay 55%");

        // Fresh settings-page edit at t=400 -> MUST win
        ScaleMemory.Selection edit = new ScaleMemory.Selection(80, "ui-edit", new ScaleMemory.WriteStamp(1, 400L));
        assertTrue(mem.synchronize(edit, false), "fresh settings edit must apply");
        assertTrue(Math.abs(mem.getScale() - 0.80f) < 1e-5f, "scale should be 80%");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void expectThrows(Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }
}
