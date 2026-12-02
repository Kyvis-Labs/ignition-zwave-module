package com.kyvislabs.zwave.client;

import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;

/**
 * Callbacks from a {@link ZWaveClient}. All of them run on one dispatcher thread, in the order the
 * server sent the messages, after the client has applied the change to its network model. Don't
 * block in them: in particular don't wait on a command future, whose reply is read by the thread
 * that feeds this one only after the callback returns.
 */
public interface ZWaveListener {

    /** start_listening completed. {@code network} is a full, fresh model: rebuild from it, don't patch. */
    void onConnected(ZWaveNetwork network);

    /** The connection that had reached {@link ConnectionState#CONNECTED} was lost. A reconnect is scheduled. */
    void onDisconnected(String reason);

    /** A connection attempt failed before reaching CONNECTED (server down, driver not ready, schema). */
    default void onConnectFailed(String reason) {
    }

    void onEvent(ZWaveEvent event);
}
