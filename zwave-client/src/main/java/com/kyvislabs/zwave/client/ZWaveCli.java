package com.kyvislabs.zwave.client;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeHealth;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;

/**
 * Read-only smoke test: connects, prints every node, optionally prints events for a while, exits.
 * Sends only the handshake commands (set_api_schema, start_listening).
 *
 * <pre>java -cp … com.kyvislabs.zwave.client.ZWaveCli ws://host:3000 [watchSeconds]</pre>
 */
public final class ZWaveCli {

    private ZWaveCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: ZWaveCli ws://host:3000 [watchSeconds]");
            System.exit(2);
        }
        int watch = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        CountDownLatch connected = new CountDownLatch(1);
        ZWaveListener listener = new ZWaveListener() {
            @Override
            public void onConnected(ZWaveNetwork network) {
                print(network);
                connected.countDown();
            }

            @Override
            public void onDisconnected(String reason) {
                System.out.println("disconnected: " + reason);
            }

            @Override
            public void onConnectFailed(String reason) {
                System.out.println("connect failed: " + reason);
            }

            @Override
            public void onEvent(ZWaveEvent event) {
                if (watch > 0) {
                    System.out.println(Instant.now() + " " + event);
                }
            }
        };
        try (ZWaveClient client = new ZWaveClient(URI.create(args[0]), ZWaveClientOptions.defaults(), listener)) {
            client.start();
            if (!connected.await(60, TimeUnit.SECONDS)) {
                System.err.println("no connection within 60 s: " + client.lastError().orElse("?"));
                System.exit(1);
            }
            if (watch > 0) {
                Thread.sleep(watch * 1000L);
            }
        }
    }

    static void print(ZWaveNetwork net) {
        var v = net.version();
        System.out.printf("server %s, driver %s, schema %d, home %s, %d nodes%n",
                v.serverVersion(), v.driverVersion(), net.schemaVersion(), v.homeIdHex(), net.nodes().size());
        Instant now = Instant.now();
        Duration margin = Duration.ofHours(1);
        Duration fallback = Duration.ofHours(24);
        System.out.printf("%4s %-7s %-5s %-38s %-18s %4s %7s %9s %-7s %4s%n",
                "id", "status", "ready", "location / name", "product", "bat", "wakeup", "seen ago", "overdue", "vals");
        for (ZWaveNode n : net.nodes()) {
            String where = (n.location() != null ? n.location() + " / " : "") + n.displayName();
            long ago = NodeHealth.secondsSinceSeen(n, now);
            System.out.printf("%4d %-7s %-5s %-38.38s %-18.18s %4s %7s %9s %-7s %4d%n",
                    n.nodeId(), n.status().label(), n.ready(), where, n.label(),
                    n.batteryLevel().map(String::valueOf).orElse("-"),
                    n.wakeUpIntervalSeconds().map(s -> s + "s").orElse("-"),
                    ago < 0 ? "never" : formatAgo(ago),
                    NodeHealth.isOverdue(n, now, margin, fallback),
                    n.values().size());
        }
    }

    private static String formatAgo(long s) {
        if (s < 120) {
            return s + "s";
        }
        if (s < 7200) {
            return s / 60 + "m";
        }
        return s / 3600 + "h" + (s % 3600) / 60 + "m";
    }
}
