package com.aether.minions.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * O(1) 256-slot hashed timing wheel executing on each {@link WorkerShard} thread at 50ms resolution.
 */
public final class TickWheel {

    private static final int WHEEL_SIZE = 256;
    private static final int WHEEL_MASK = WHEEL_SIZE - 1;

    @SuppressWarnings("unchecked")
    private final List<WheelEntry>[] buckets = new List[WHEEL_SIZE];
    private final List<WheelEntry> overflow = new ArrayList<>();
    private long currentTick = 0L;
    private int activeEntries = 0;

    public TickWheel() {
        for (int i = 0; i < WHEEL_SIZE; i++) {
            buckets[i] = new ArrayList<>(4);
        }
    }

    public TimerHandle schedule(Runnable task, long delayTicks) {
        if (task == null) {
            return TimerHandle.NOOP;
        }
        long clamped = Math.max(1L, delayTicks);
        long deadline = currentTick + clamped;
        WheelEntry entry = new WheelEntry(task, deadline);
        if (clamped < WHEEL_SIZE) {
            buckets[(int) (deadline & WHEEL_MASK)].add(entry);
        } else {
            overflow.add(entry);
        }
        activeEntries++;
        return entry;
    }

    public int advanceBy(long ticks, Consumer<Throwable> errorHandler) {
        int count = 0;
        long steps = Math.max(0L, ticks);
        for (long i = 0L; i < steps; i++) {
            count += advanceOneTick(errorHandler);
        }
        return count;
    }

    public int advanceOneTick(Consumer<Throwable> errorHandler) {
        currentTick++;
        if (!overflow.isEmpty()) {
            long maxWheelDeadline = currentTick + WHEEL_SIZE - 1L;
            for (int i = overflow.size() - 1; i >= 0; i--) {
                WheelEntry entry = overflow.get(i);
                if (entry.cancelled) {
                    overflow.remove(i);
                    activeEntries = Math.max(0, activeEntries - 1);
                } else if (entry.deadlineTick <= maxWheelDeadline) {
                    overflow.remove(i);
                    long slotTick = Math.max(currentTick, entry.deadlineTick);
                    buckets[(int) (slotTick & WHEEL_MASK)].add(entry);
                }
            }
        }

        List<WheelEntry> bucket = buckets[(int) (currentTick & WHEEL_MASK)];
        if (bucket.isEmpty()) {
            return 0;
        }
        int executed = 0;
        List<WheelEntry> due = new ArrayList<>(bucket);
        bucket.clear();
        for (int i = 0, size = due.size(); i < size; i++) {
            WheelEntry entry = due.get(i);
            activeEntries = Math.max(0, activeEntries - 1);
            if (entry.cancelled) {
                continue;
            }
            try {
                entry.task.run();
            } catch (Throwable t) {
                if (errorHandler != null) {
                    errorHandler.accept(t);
                }
            }
            executed++;
        }
        return executed;
    }

    public long ticksUntilNextDue() {
        long min = Long.MAX_VALUE;
        for (int offset = 1; offset <= WHEEL_SIZE; offset++) {
            List<WheelEntry> bucket = buckets[(int) ((currentTick + offset) & WHEEL_MASK)];
            for (int i = 0, size = bucket.size(); i < size; i++) {
                if (!bucket.get(i).cancelled) {
                    min = Math.min(min, offset);
                    break;
                }
            }
            if (min != Long.MAX_VALUE) {
                break;
            }
        }
        for (int i = 0, size = overflow.size(); i < size; i++) {
            WheelEntry entry = overflow.get(i);
            if (!entry.cancelled) {
                min = Math.min(min, Math.max(1L, entry.deadlineTick - currentTick));
            }
        }
        return min;
    }

    public int size() {
        return activeEntries;
    }

    public void clear() {
        for (List<WheelEntry> bucket : buckets) {
            bucket.clear();
        }
        overflow.clear();
        activeEntries = 0;
    }

    public long currentTick() {
        return currentTick;
    }

    public interface TimerHandle {
        TimerHandle NOOP = new TimerHandle() {
            @Override
            public void cancel() {
            }

            @Override
            public boolean isCancelled() {
                return true;
            }
        };

        void cancel();

        boolean isCancelled();
    }

    private static final class WheelEntry implements TimerHandle {
        private final Runnable task;
        private final long deadlineTick;
        private volatile boolean cancelled;

        private WheelEntry(Runnable task, long deadlineTick) {
            this.task = task;
            this.deadlineTick = deadlineTick;
        }

        @Override
        public void cancel() {
            this.cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }
}
