package com.kyvislabs.zwave.client.event;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ValueMetadata;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;

/**
 * Turns the {@code event} object of an event message into a {@link ZWaveEvent}. Pure: it doesn't
 * touch the network model, except that value events reuse the metadata of the value already known
 * (value events don't carry metadata). A malformed event becomes {@link ZWaveEvent.Other}.
 */
public final class EventParser {

    /** Looks up the known value, for its metadata and ccVersion. May return null. */
    @FunctionalInterface
    public interface ValueLookup {
        ZWaveValue find(int nodeId, ValueId id);
    }

    private EventParser() {
    }

    public static ZWaveEvent parse(JsonObject event, ValueLookup known) {
        String source = ZWaveJson.string(event, "source");
        String name = ZWaveJson.string(event, "event");
        try {
            ZWaveEvent e = parseOrNull(source, name, event, known);
            return e != null ? e : new ZWaveEvent.Other(source, name, event);
        } catch (RuntimeException ex) {
            return new ZWaveEvent.Other(source, name, event);
        }
    }

    private static ZWaveEvent parseOrNull(String source, String name, JsonObject ev, ValueLookup known) {
        if (name == null) {
            return null;
        }
        if ("controller".equals(source)) {
            return switch (name) {
                case "node added" -> {
                    JsonObject node = ZWaveJson.object(ev, "node");
                    yield node != null ? new ZWaveEvent.NodeAdded(ZWaveNode.fromState(node)) : null;
                }
                case "node removed" -> {
                    JsonObject node = ZWaveJson.object(ev, "node");
                    Integer id = node != null ? ZWaveJson.integer(node, "nodeId") : ZWaveJson.integer(ev, "nodeId");
                    yield id != null ? new ZWaveEvent.NodeRemoved(id) : null;
                }
                case "statistics updated" -> new ZWaveEvent.ControllerStatistics(ZWaveJson.object(ev, "statistics"));
                default -> null;
            };
        }
        if (!"node".equals(source)) {
            return null;
        }
        Integer nodeIdBoxed = ZWaveJson.integer(ev, "nodeId");
        if (nodeIdBoxed == null) {
            return null;
        }
        int nodeId = nodeIdBoxed;
        NodeStatus old = NodeStatus.fromCode(ZWaveJson.integer(ev, "oldStatus"));
        return switch (name) {
            case "value added" -> valueChanged(nodeId, ZWaveEvent.ValueChange.ADDED, ev, known);
            case "value updated" -> valueChanged(nodeId, ZWaveEvent.ValueChange.UPDATED, ev, known);
            case "value removed" -> valueChanged(nodeId, ZWaveEvent.ValueChange.REMOVED, ev, known);
            case "value notification" -> {
                JsonObject args = ZWaveJson.object(ev, "args");
                yield args != null
                        ? new ZWaveEvent.ValueNotification(nodeId, valueFrom(nodeId, args, args.get("value"), known))
                        : null;
            }
            case "metadata updated" -> {
                JsonObject args = ZWaveJson.object(ev, "args");
                if (args == null) {
                    yield null;
                }
                ZWaveValue base = valueFrom(nodeId, args, null, known);
                ZWaveValue prior = known != null ? known.find(nodeId, base.id()) : null;
                ZWaveValue v = (prior != null ? prior : base)
                        .withMetadata(new ValueMetadata(ZWaveJson.object(args, "metadata")));
                yield new ZWaveEvent.MetadataUpdated(nodeId, v);
            }
            case "notification" -> new ZWaveEvent.Notification(nodeId,
                    ZWaveJson.integer(ev, "ccId", -1),
                    ZWaveJson.integer(ev, "endpointIndex"),
                    ZWaveJson.object(ev, "args"));
            case "wake up" -> new ZWaveEvent.NodeStatusChanged(nodeId, NodeStatus.AWAKE, old);
            case "sleep" -> new ZWaveEvent.NodeStatusChanged(nodeId, NodeStatus.ASLEEP, old);
            case "dead" -> new ZWaveEvent.NodeStatusChanged(nodeId, NodeStatus.DEAD, old);
            case "alive" -> new ZWaveEvent.NodeStatusChanged(nodeId, NodeStatus.ALIVE, old);
            case "ready" -> {
                JsonObject state = ZWaveJson.object(ev, "nodeState");
                yield state != null ? new ZWaveEvent.NodeReady(nodeId, ZWaveNode.fromState(state)) : null;
            }
            case "interview completed" -> new ZWaveEvent.InterviewCompleted(nodeId);
            case "interview started", "interview stage completed", "interview failed" ->
                    new ZWaveEvent.InterviewProgress(nodeId, name, ZWaveJson.object(ev, "args"));
            case "statistics updated" -> {
                JsonObject stats = ZWaveJson.object(ev, "statistics");
                yield new ZWaveEvent.NodeStatistics(nodeId, stats, ZWaveJson.instant(stats, "lastSeen"));
            }
            default -> null;
        };
    }

    private static ZWaveEvent valueChanged(int nodeId, ZWaveEvent.ValueChange change, JsonObject ev,
                                           ValueLookup known) {
        JsonObject args = ZWaveJson.object(ev, "args");
        if (args == null) {
            return null;
        }
        JsonElement newValue = change == ZWaveEvent.ValueChange.REMOVED ? args.get("prevValue") : args.get("newValue");
        ZWaveValue v = valueFrom(nodeId, args, newValue, known);
        JsonElement prev = change == ZWaveEvent.ValueChange.REMOVED ? null : ZWaveJson.element(args, "prevValue");
        return new ZWaveEvent.ValueChanged(nodeId, change, v, prev);
    }

    /** Builds a value from event args, taking metadata and ccVersion from the known value when there is one. */
    private static ZWaveValue valueFrom(int nodeId, JsonObject args, JsonElement value, ValueLookup known) {
        ValueId id = ValueId.fromJson(args);
        ZWaveValue prior = known != null ? known.find(nodeId, id) : null;
        JsonObject meta = ZWaveJson.object(args, "metadata");
        return new ZWaveValue(id,
                firstNonNull(ZWaveJson.string(args, "commandClassName"), prior != null ? prior.commandClassName() : null),
                firstNonNull(ZWaveJson.string(args, "propertyName"), prior != null ? prior.propertyName() : null),
                firstNonNull(ZWaveJson.string(args, "propertyKeyName"), prior != null ? prior.propertyKeyName() : null),
                prior != null ? prior.ccVersion() : 0,
                meta != null ? new ValueMetadata(meta) : prior != null ? prior.metadata() : ValueMetadata.EMPTY,
                value);
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
