package com.kyvislabs.zwave.client.model;

import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/**
 * The outcome of {@code node.set_value}. At schema 29+ the server replies {@code {result: {status,
 * message?}}}; codes match the driver's SetValueStatus.
 */
public record SetValueResult(Status status, int code, String message) {

    public enum Status {
        /** The device reports no support for this command. */
        NO_DEVICE_SUPPORT(0),
        /** The device accepted the command and is working on it (or it is queued for a sleeping node). */
        WORKING(1),
        /** The device rejected the command. */
        FAIL(2),
        ENDPOINT_NOT_FOUND(3),
        /** The CC has no setValue implementation in the driver. */
        NOT_IMPLEMENTED(4),
        /** The value (or a related one) is invalid. */
        INVALID_VALUE(5),
        /** Sent, but whether it was executed is unknown (no Supervision). */
        SUCCESS_UNSUPERVISED(254),
        SUCCESS(255),
        UNKNOWN(-1);

        final int code;

        Status(int code) {
            this.code = code;
        }

        static Status of(int code) {
            for (Status s : values()) {
                if (s.code == code) {
                    return s;
                }
            }
            return UNKNOWN;
        }
    }

    /** Parses the command result; also accepts the pre-29 {@code {success: bool}} form. */
    public static SetValueResult fromCommandResult(JsonObject r) {
        JsonObject inner = ZWaveJson.object(r, "result");
        if (inner != null && inner.has("status")) {
            int code = ZWaveJson.integer(inner, "status", -1);
            return new SetValueResult(Status.of(code), code, ZWaveJson.string(inner, "message"));
        }
        if (r != null && r.has("success")) {
            boolean ok = ZWaveJson.bool(r, "success", false);
            return new SetValueResult(ok ? Status.SUCCESS_UNSUPERVISED : Status.FAIL, ok ? 254 : 2, null);
        }
        return new SetValueResult(Status.UNKNOWN, -1, "unrecognised set_value result: " + r);
    }

    /** The device accepted the command, or it was sent without confirmation. */
    public boolean accepted() {
        return status == Status.SUCCESS || status == Status.SUCCESS_UNSUPERVISED || status == Status.WORKING;
    }

    @Override
    public String toString() {
        return status + (message != null && !message.isEmpty() ? " (" + message + ")" : "");
    }
}
