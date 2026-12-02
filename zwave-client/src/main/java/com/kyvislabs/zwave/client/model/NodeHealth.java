package com.kyvislabs.zwave.client.model;

import java.time.Duration;
import java.time.Instant;

/**
 * Whether a node has stopped reporting. Z-Wave JS marks a node dead only when a message to it
 * fails, and nothing is sent to a sleeping node, so a battery sensor that has gone silent stays
 * "asleep" forever. LastSeen against the Wake Up interval catches that.
 *
 * <ul>
 *   <li>Dead → overdue.</li>
 *   <li>Sleeping node with a Wake Up interval → overdue when LastSeen is older than
 *       2 × interval + margin, or unknown.</li>
 *   <li>Sleeping node without a usable interval (none, or 0 = wake-up disabled) → overdue when
 *       LastSeen is older than {@code fallback} + margin.</li>
 *   <li>Listening nodes → overdue only when dead; the driver notices failed messages to them.</li>
 * </ul>
 */
public final class NodeHealth {

    private NodeHealth() {
    }

    public static boolean isOverdue(ZWaveNode node, Instant now, Duration margin, Duration fallback) {
        if (node.status() == NodeStatus.DEAD) {
            return true;
        }
        if (!node.isSleepingNode()) {
            return false;
        }
        Duration allowed = allowedSilence(node, margin, fallback);
        Instant seen = node.lastSeen();
        return seen == null || Duration.between(seen, now).compareTo(allowed) > 0;
    }

    /** How long a node may be silent before it is overdue. */
    public static Duration allowedSilence(ZWaveNode node, Duration margin, Duration fallback) {
        int interval = node.wakeUpIntervalSeconds().orElse(0);
        Duration base = interval > 0 ? Duration.ofSeconds(2L * interval) : fallback;
        return base.plus(margin);
    }

    /** Seconds since LastSeen, or -1 when never seen. */
    public static long secondsSinceSeen(ZWaveNode node, Instant now) {
        Instant seen = node.lastSeen();
        return seen == null ? -1 : Math.max(0, Duration.between(seen, now).getSeconds());
    }
}
