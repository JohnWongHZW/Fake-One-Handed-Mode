package com.johnwong.onehandedmode;

import java.util.Objects;
import java.util.UUID;

/**
 * Atomic scale state synchronization between settings edits and live side-strip drag resizes.
 * Adapted from wushidia/OnehandedMode ScaleMemory logic to prevent stale or unstamped reads
 * from overwriting newer user selections.
 */
public final class ScaleMemory {
    public static final class WriteStamp {
        public final int boot;
        public final long time;

        public WriteStamp(int boot, long time) {
            this.boot = boot;
            this.time = time;
        }

        public boolean canReplace(WriteStamp saved) {
            if (saved == null || saved.boot < 0) return true;
            // Never allow an unstamped/default preference read (boot < 0) to clobber a stamped edit
            if (boot < 0) return false;
            return saved.boot != boot || time >= saved.time;
        }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof WriteStamp)) return false;
            WriteStamp that = (WriteStamp) o;
            return boot == that.boot && time == that.time;
        }

        @Override public int hashCode() {
            return Objects.hash(boot, time);
        }
    }

    public static final class Selection {
        public final int percent;
        public final String changeId;
        public final WriteStamp stamp;

        public Selection(int percent, String changeId, WriteStamp stamp) {
            this.percent = Geometry.clampPercent(percent);
            this.changeId = changeId == null ? "" : changeId;
            this.stamp = stamp == null ? new WriteStamp(-1, 0L) : stamp;
        }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Selection)) return false;
            Selection that = (Selection) o;
            return percent == that.percent && changeId.equals(that.changeId) && stamp.equals(that.stamp);
        }

        @Override public int hashCode() {
            return Objects.hash(percent, changeId, stamp);
        }
    }

    public static final class SaveResult {
        public final int percent;
        public final String changeId;
        public final WriteStamp stamp;

        SaveResult(int percent, String changeId, WriteStamp stamp) {
            this.percent = percent;
            this.changeId = changeId;
            this.stamp = stamp;
        }
    }

    private float scale;
    private Selection observed;
    private WriteStamp liveStamp;
    private final String dragPrefix;
    private long dragSequence;
    private String latestDragId;

    public ScaleMemory(Selection initial) {
        this(initial, UUID.randomUUID().toString());
    }

    public ScaleMemory(Selection initial, String sessionId) {
        this.scale = initial.percent / 100f;
        this.observed = initial;
        this.liveStamp = initial.stamp;
        this.dragPrefix = sessionId + ":";
    }

    public float getScale() {
        return scale;
    }

    public void preview(float value) {
        this.scale = value;
    }

    public SaveResult finishDrag(int percent, WriteStamp stamp) {
        int clamped = Geometry.clampPercent(percent);
        String changeId = dragPrefix + (++dragSequence);
        latestDragId = changeId;
        liveStamp = stamp;
        scale = clamped / 100f;
        return new SaveResult(clamped, changeId, stamp);
    }

    public boolean synchronize(Selection saved, boolean dragging) {
        if (saved.equals(observed)) return false;
        observed = saved;
        if (dragging) return false;
        if (!saved.stamp.canReplace(liveStamp)) return false;
        if (saved.changeId.startsWith(dragPrefix)) {
            if (!saved.changeId.equals(latestDragId)) return false;
        } else {
            latestDragId = null;
        }
        float next = saved.percent / 100f;
        liveStamp = saved.stamp;
        boolean changed = Math.abs(next - scale) > 0.0001f;
        scale = next;
        return changed;
    }
}
