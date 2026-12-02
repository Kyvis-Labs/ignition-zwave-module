package com.kyvislabs.zwave.client;

public enum ConnectionState {
    /** Not connected; a reconnect may be scheduled. */
    DISCONNECTED,
    /** Socket opening or handshake (version, set_api_schema, start_listening) in progress. */
    CONNECTING,
    /** start_listening completed; the network model is current and events are flowing. */
    CONNECTED,
    /** {@link ZWaveClient#close()} was called. */
    CLOSED
}
