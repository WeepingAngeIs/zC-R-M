package dev.anya.crmp.client;

import java.util.Objects;

/** Tick-based hysteresis. A forced transition still has to become stable. */
public final class TransitionGate {
    private String pending;
    private String active;
    private long pendingSince;
    private long activeSince;
    private boolean initialized;

    public boolean update(String desired, long tick, int settleTicks, int minimumTicks, boolean force) {
        if (!initialized) {
            initialized = true;
            pending = active = desired;
            pendingSince = activeSince = tick;
            return true;
        }
        if (!Objects.equals(desired, pending)) {
            pending = desired;
            pendingSince = tick;
        }
        if (Objects.equals(desired, active)) return false;
        if (tick - pendingSince < settleTicks) return false;
        if (!force && tick - activeSince < minimumTicks) return false;
        active = desired;
        activeSince = tick;
        return true;
    }

    public void reset() { initialized = false; }
    public String active() { return active; }
}
