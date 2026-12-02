package com.kyvislabs.zwave.client;

import java.time.Duration;

/**
 * Timing for a {@link ZWaveClient}.
 *
 * @param connectTimeout        TCP and websocket upgrade timeout
 * @param requestTimeout        default timeout for commands, and for each handshake step
 * @param reconnectInitial      first reconnect delay; doubles per failed attempt
 * @param reconnectMax          cap on the reconnect delay, so a down server is retried at least this often
 * @param connectionLostTimeout websocket ping interval; the connection is dropped when no pong arrives
 *                              within 1.5× of it. Zero disables (not recommended: a half-open socket
 *                              after a network drop would look connected forever)
 */
public record ZWaveClientOptions(
        Duration connectTimeout,
        Duration requestTimeout,
        Duration reconnectInitial,
        Duration reconnectMax,
        Duration connectionLostTimeout) {

    public static ZWaveClientOptions defaults() {
        return new ZWaveClientOptions(
                Duration.ofSeconds(10), Duration.ofSeconds(30),
                Duration.ofSeconds(1), Duration.ofSeconds(10), Duration.ofSeconds(30));
    }

    public ZWaveClientOptions withRequestTimeout(Duration d) {
        return new ZWaveClientOptions(connectTimeout, d, reconnectInitial, reconnectMax, connectionLostTimeout);
    }

    public ZWaveClientOptions withReconnect(Duration initial, Duration max) {
        return new ZWaveClientOptions(connectTimeout, requestTimeout, initial, max, connectionLostTimeout);
    }

    public ZWaveClientOptions withConnectionLostTimeout(Duration d) {
        return new ZWaveClientOptions(connectTimeout, requestTimeout, reconnectInitial, reconnectMax, d);
    }
}
