package com.kyvislabs.zwave.client.event;

import java.time.Instant;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;

/** A server event, typed. Anything the client doesn't model arrives as {@link Other}. */
public sealed interface ZWaveEvent {

    enum ValueChange { ADDED, UPDATED, REMOVED }

    /**
     * {@code value added / updated / removed}. {@code value} is the value after the change (for
     * REMOVED, the value as it was). {@code prevValue} is the server's, or null.
     */
    record ValueChanged(int nodeId, ValueChange change, ZWaveValue value, JsonElement prevValue)
            implements ZWaveEvent {
    }

    /** {@code value notification}: a stateless value such as a Central Scene key press. */
    record ValueNotification(int nodeId, ZWaveValue value) implements ZWaveEvent {
    }

    /** {@code metadata updated}; {@code value} carries the new metadata. */
    record MetadataUpdated(int nodeId, ZWaveValue value) implements ZWaveEvent {
    }

    /** {@code notification}: a CC-specific event (Notification CC, Entry Control, …). */
    record Notification(int nodeId, int commandClass, Integer endpoint, JsonObject args) implements ZWaveEvent {
    }

    /** {@code wake up}, {@code sleep}, {@code dead} or {@code alive}. {@code oldStatus} may be UNKNOWN. */
    record NodeStatusChanged(int nodeId, NodeStatus status, NodeStatus oldStatus) implements ZWaveEvent {
    }

    /** {@code ready}: the node's full state was re-sent and replaced in the model. */
    record NodeReady(int nodeId, ZWaveNode node) implements ZWaveEvent {
    }

    record InterviewCompleted(int nodeId) implements ZWaveEvent {
    }

    /** Interview stage progress or failure ({@code interview started/stage completed/failed}). */
    record InterviewProgress(int nodeId, String event, JsonObject args) implements ZWaveEvent {
    }

    /** Controller {@code node added}; the node is in the model already. */
    record NodeAdded(ZWaveNode node) implements ZWaveEvent {
    }

    /** Controller {@code node removed}; the node is gone from the model. */
    record NodeRemoved(int nodeId) implements ZWaveEvent {
    }

    /** Node {@code statistics updated}. {@code lastSeen} is taken from it when present. */
    record NodeStatistics(int nodeId, JsonObject statistics, Instant lastSeen) implements ZWaveEvent {
    }

    /** Controller {@code statistics updated}. */
    record ControllerStatistics(JsonObject statistics) implements ZWaveEvent {
    }

    /** Anything else, unparsed. */
    record Other(String source, String event, JsonObject raw) implements ZWaveEvent {
    }
}
