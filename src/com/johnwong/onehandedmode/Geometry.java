package com.johnwong.onehandedmode;

/** Pure geometry helpers with zero Android dependencies so host unit tests run directly. */
public final class Geometry {
    private Geometry() {}

    public static float percentScale(int percent) {
        if (percent < Protocol.MIN_PERCENT || percent > Protocol.MAX_PERCENT) {
            throw new IllegalArgumentException("缩放比例需在 " + Protocol.MIN_PERCENT + "%–" + Protocol.MAX_PERCENT + "% 之间");
        }
        return percent / 100f;
    }

    public static int clampPercent(int percent) {
        return Math.max(Protocol.MIN_PERCENT, Math.min(Protocol.MAX_PERCENT, percent));
    }

    public static int clampHoldMs(int holdMs) {
        return Math.max(Protocol.MIN_HOLD_MS, Math.min(Protocol.MAX_HOLD_MS, holdMs));
    }

    public static float circularEaseOut(float fraction) {
        float clamped = Math.max(0f, Math.min(1f, fraction));
        float f = clamped - 1f;
        return (float) Math.sqrt(Math.max(0f, 1f - f * f));
    }

    public static int[] handFrame(int width, int height, float scale, boolean left) {
        if (width < 320 || height <= width || !Float.isFinite(scale)
                || scale < Protocol.MIN_PERCENT / 100f || scale > Protocol.MAX_PERCENT / 100f) {
            throw new IllegalArgumentException("仅支持竖屏等比单手模式");
        }
        int w = Math.round(width * scale);
        int h = Math.round(height * scale);
        return new int[] {left ? 0 : width - w, height - h, left ? w : width, height};
    }

    /**
     * 3x3 row-major matrix mapping logical portrait coordinates (u, v) into physical display
     * coordinates (physX, physY) for proportional One-Handed Mode:
     *   physX = scale * u + left
     *   physY = scale * v + top
     */
    public static float[] oneHandedForwardMatrixValues(float scale, float left, float top) {
        return new float[] {
            scale, 0f,    left,
            0f,    scale, top,
            0f,    0f,    1f
        };
    }

    /**
     * Exact inverse of {@link #oneHandedForwardMatrixValues(float, float, float)}, mapping
     * physical display coordinates (physX, physY) back into logical portrait coordinates (u, v).
     */
    public static float[] oneHandedInverseMatrixValues(float scale, float left, float top) {
        float inv = 1f / scale;
        return new float[] {
            inv, 0f,  -left * inv,
            0f,  inv, -top * inv,
            0f,  0f,  1f
        };
    }

    /**
     * Uniform scale factor to fit a full portrait screen (width x height) rotated 90 degrees
     * inside the camera-side (left 1/3 when held landscape with front camera on the left) viewport.
     */
    public static float lubenweiScale(int nativeWidth, int nativeHeight) {
        if (nativeWidth < 320 || nativeHeight <= nativeWidth) {
            throw new IllegalArgumentException("Unsupported display geometry");
        }
        float byHeight = (float) nativeWidth / (float) nativeHeight;
        float byThird = ((float) nativeHeight / 3f) / (float) nativeWidth;
        return Math.min(byHeight, byThird);
    }

    /** Horizontal physical origin (X offset) of the 90-degree CW rotated Lubenwei viewport. */
    public static float lubenweiTargetX(int nativeWidth, int nativeHeight) {
        float s = lubenweiScale(nativeWidth, nativeHeight);
        return (nativeWidth + s * nativeHeight) / 2f;
    }

    /**
     * 3x3 row-major matrix mapping logical portrait coordinates (u, v) into physical display
     * coordinates (physX, physY) for the camera-side left-1/3 landscape viewport:
     *   physX = -s * v + targetX
     *   physY =  s * u
     */
    public static float[] lubenweiForwardMatrixValues(int nativeWidth, int nativeHeight) {
        float s = lubenweiScale(nativeWidth, nativeHeight);
        float targetX = (nativeWidth + s * nativeHeight) / 2f;
        return new float[] {
            0f, -s, targetX,
            s,  0f, 0f,
            0f, 0f, 1f
        };
    }

    /**
     * Exact inverse of {@link #lubenweiForwardMatrixValues(int, int)}, mapping physical display
     * coordinates (physX, physY) back into logical portrait coordinates (u, v):
     *   u =  physY / s
     *   v = (targetX - physX) / s
     */
    public static float[] lubenweiInverseMatrixValues(int nativeWidth, int nativeHeight) {
        float s = lubenweiScale(nativeWidth, nativeHeight);
        float invS = 1f / s;
        float targetX = (nativeWidth + s * nativeHeight) / 2f;
        return new float[] {
            0f,    invS, 0f,
            -invS, 0f,   targetX * invS,
            0f,    0f,   1f
        };
    }
}
