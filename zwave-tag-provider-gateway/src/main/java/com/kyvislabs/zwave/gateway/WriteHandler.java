package com.kyvislabs.zwave.gateway;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

import com.google.gson.JsonElement;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.kyvislabs.zwave.client.ZWaveClient;
import com.kyvislabs.zwave.client.ZWaveException;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.SetValueResult;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import org.slf4j.Logger;

/**
 * Tag writes and command triggers. Value writes become {@code node.set_value} and the write's
 * quality reflects the device's answer, never a silent Good:
 *
 * <ul>
 *   <li>Success, SuccessUnsupervised → Good; Working → Good_WritePending;</li>
 *   <li>Fail → Bad_Failure; InvalidValue or out of range → Bad_OutOfRange;
 *       NoDeviceSupport / EndpointNotFound / NotImplemented → Bad_Unsupported;</li>
 *   <li>not writeable → Bad_ReadOnly; not connected → Bad_NotConnected; timeout → Error_TimeoutExpired.</li>
 * </ul>
 *
 * <p>A write to a sleeping node is queued by the driver until the node wakes (hours, for a leak
 * sensor). It returns Good_WritePending at once and its real outcome lands in the node's
 * {@code Commands/LastResult}; nothing ever waits on a wake-up. The tag value itself is never set
 * optimistically: it changes when the driver reports the new value.
 */
final class WriteHandler {

    static final Duration WRITE_TIMEOUT = Duration.ofSeconds(30);

    private final NetworkProjector projector;
    private final Supplier<ZWaveClient> client;
    private final Logger logger;
    private final Duration timeout;

    WriteHandler(NetworkProjector projector, Supplier<ZWaveClient> client, Logger logger) {
        this(projector, client, logger, WRITE_TIMEOUT);
    }

    WriteHandler(NetworkProjector projector, Supplier<ZWaveClient> client, Logger logger, Duration timeout) {
        this.projector = projector;
        this.client = client;
        this.logger = logger;
        this.timeout = timeout;
    }

    CompletableFuture<QualityCode> write(String path, Object value) {
        if (path.startsWith(NetworkProjector.COMMANDS + "/")) {
            return command(null, path.substring(NetworkProjector.COMMANDS.length() + 1), path, value);
        }
        String[] parts = path.split("/");
        if (parts.length >= 4 && parts[0].equals(TagNames.NODES) && parts[2].equals(NetworkProjector.COMMANDS)) {
            Integer nodeId = parseInt(parts[1]);
            if (nodeId != null && parts.length == 4) {
                return command(nodeId, parts[3], path, value);
            }
        }
        return writeValue(path, value);
    }

    // ---------------------------------------------------------------- values

    private CompletableFuture<QualityCode> writeValue(String path, Object value) {
        ZWaveClient c = client.get();
        if (c == null || !c.isConnected()) {
            return done(QualityCode.Bad_NotConnected);
        }
        NetworkProjector.Target t = projector.target(path);
        if (t == null) {
            return done(QualityCode.Bad_ReadOnly);
        }
        if (!t.value().metadata().writeable()) {
            return done(QualityCode.Bad_ReadOnly);
        }
        JsonElement json;
        try {
            json = ValueMapping.toJson(t.value(), value);
        } catch (IllegalArgumentException e) {
            projector.commandResult(t.nodeId(), "Write " + relative(t) + " refused: " + e.getMessage());
            return done(QualityCode.Bad_OutOfRange);
        }
        String what = "Set " + relative(t) + " = " + json;
        projector.commandIssued(t.nodeId(), what);
        logger.info("Node {}: {}", t.nodeId(), what);

        boolean asleep = isAsleep(t.node());
        CompletableFuture<SetValueResult> f = c.setValue(t.nodeId(), t.value().id(), json, null,
                asleep ? null : timeout);
        f.whenComplete((r, err) -> {
            String outcome = err != null ? "failed: " + message(err) : r.toString();
            projector.commandResult(t.nodeId(), what + ": " + outcome);
            if (err != null || !r.accepted()) {
                logger.warn("Node {}: {}: {}", t.nodeId(), what, outcome);
            }
        });
        if (asleep) {
            projector.commandResult(t.nodeId(), what + ": queued until the node wakes");
            return done(QualityCode.Good_WritePending);
        }
        return f.handle((r, err) -> err != null ? errorQuality(err) : quality(r));
    }

    static QualityCode quality(SetValueResult r) {
        return switch (r.status()) {
            case SUCCESS, SUCCESS_UNSUPERVISED -> QualityCode.Good;
            case WORKING -> QualityCode.Good_WritePending;
            case INVALID_VALUE -> QualityCode.Bad_OutOfRange;
            case NO_DEVICE_SUPPORT, ENDPOINT_NOT_FOUND, NOT_IMPLEMENTED -> QualityCode.Bad_Unsupported;
            case FAIL, UNKNOWN -> QualityCode.Bad_Failure;
        };
    }

    private static QualityCode errorQuality(Throwable err) {
        Throwable t = unwrap(err);
        if (t instanceof ZWaveException z) {
            return switch (z.getErrorCode()) {
                case ZWaveException.TIMEOUT -> QualityCode.Error_TimeoutExpired;
                case ZWaveException.CONNECTION -> QualityCode.Bad_NotConnected;
                default -> QualityCode.Bad_Failure;
            };
        }
        return QualityCode.Bad_Failure;
    }

    // ---------------------------------------------------------------- commands

    /** Handles a write to a command tag. {@code nodeId} null means the root Commands folder. */
    private CompletableFuture<QualityCode> command(Integer nodeId, String name, String path, Object value) {
        boolean trigger = isTriggered(value);
        switch (name) {
            case "RefreshAll", "RefreshValues", "Ping", "DumpState" -> {
                if (nodeId == null && !name.equals("RefreshAll") || nodeId != null && name.equals("RefreshAll")) {
                    return done(QualityCode.Bad_NotFound);
                }
                if (!trigger) {
                    projector.setCommandTag(path, DataType.Boolean, false);
                    return done(QualityCode.Good);
                }
                projector.setCommandTag(path, DataType.Boolean, true);
                QualityCode q = run(nodeId, name, null);
                projector.setCommandTag(path, DataType.Boolean, false);
                return done(q);
            }
            case "PollValue" -> {
                String rel = value == null ? "" : value.toString().strip();
                projector.setCommandTag(path, DataType.String, rel);
                return done(rel.isEmpty() ? QualityCode.Good : run(nodeId, name, rel));
            }
            default -> {
                return done(QualityCode.Bad_ReadOnly);
            }
        }
    }

    /** Starts a command; its outcome lands in LastResult. Returns the quality of the trigger write. */
    QualityCode run(Integer nodeId, String name, String arg) {
        ZWaveClient c = client.get();
        if (c == null || !c.isConnected()) {
            return QualityCode.Bad_NotConnected;
        }
        switch (name) {
            case "RefreshAll" -> {
                List<Integer> ids = projector.nodeIds();
                projector.commandIssued(null, "RefreshAll (" + ids.size() + " nodes)");
                CompletableFuture<?>[] all = ids.stream()
                        .map(id -> refresh(c, id))
                        .toArray(CompletableFuture[]::new);
                CompletableFuture.allOf(all).whenComplete((ok, err) ->
                        projector.commandResult(null, "RefreshAll: all " + ids.size() + " nodes refreshed"));
                projector.commandResult(null, "RefreshAll: sent; sleeping nodes refresh when they wake");
                return QualityCode.Good;
            }
            case "RefreshValues" -> {
                if (projector.node(nodeId) == null) {
                    return QualityCode.Bad_NotFound;
                }
                projector.commandIssued(nodeId, "RefreshValues");
                if (isAsleep(projector.node(nodeId))) {
                    projector.commandResult(nodeId, "RefreshValues: queued until the node wakes");
                }
                refresh(c, nodeId);
                return QualityCode.Good;
            }
            case "Ping" -> {
                if (projector.node(nodeId) == null) {
                    return QualityCode.Bad_NotFound;
                }
                projector.commandIssued(nodeId, "Ping");
                c.ping(nodeId, timeout).whenComplete((ok, err) -> projector.commandResult(nodeId,
                        err != null ? "Ping failed: " + message(err) : ok ? "Ping: responded" : "Ping: no response"));
                return QualityCode.Good;
            }
            case "DumpState" -> {
                String json = c.rawNodeState(nodeId).map(Object::toString).orElse(null);
                if (json == null) {
                    return QualityCode.Bad_NotFound;
                }
                projector.commandIssued(nodeId, "DumpState");
                logger.info("Node {} state: {}", nodeId, json);
                projector.commandResult(nodeId, "DumpState: " + json.length() + " characters written to the gateway log");
                return QualityCode.Good;
            }
            case "PollValue" -> {
                NetworkProjector.Target t = projector.target(TagNames.node(nodeId) + "/" + arg);
                if (t == null) {
                    projector.commandResult(nodeId, "PollValue: no value tag '" + arg + "' on this node");
                    return QualityCode.Bad_NotFound;
                }
                projector.commandIssued(nodeId, "PollValue " + arg);
                c.pollValue(nodeId, t.value().id(), isAsleep(t.node()) ? null : timeout)
                        .whenComplete((v, err) -> projector.commandResult(nodeId,
                                err != null ? "PollValue " + arg + " failed: " + message(err)
                                        : "PollValue " + arg + ": " + v));
                return QualityCode.Good;
            }
            default -> {
                return QualityCode.Bad_NotFound;
            }
        }
    }

    private CompletableFuture<Void> refresh(ZWaveClient c, int nodeId) {
        return c.refreshValues(nodeId, null).whenComplete((ok, err) -> projector.commandResult(nodeId,
                err != null ? "RefreshValues failed: " + message(err) : "RefreshValues: done"));
    }

    // ---------------------------------------------------------------- helpers

    static boolean isAsleep(ZWaveNode node) {
        return node != null && node.isSleepingNode() && node.status() != NodeStatus.AWAKE;
    }

    /** A command tag fires on any truthy write: true, non-zero, or a non-empty string other than "false". */
    static boolean isTriggered(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.doubleValue() != 0;
        }
        if (value instanceof String s) {
            String t = s.strip();
            return !t.isEmpty() && !t.equalsIgnoreCase("false") && !t.equals("0");
        }
        return false;
    }

    private static String relative(NetworkProjector.Target t) {
        return t.path().substring(TagNames.node(t.nodeId()).length() + 1);
    }

    private static Integer parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Throwable unwrap(Throwable t) {
        while (t instanceof CompletionException && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    static String message(Throwable t) {
        Throwable u = unwrap(t);
        return u.getMessage() != null ? u.getMessage() : u.toString();
    }

    private static CompletableFuture<QualityCode> done(QualityCode q) {
        return CompletableFuture.completedFuture(q);
    }
}
