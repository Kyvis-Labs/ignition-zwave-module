package com.kyvislabs.zwave.client;

import com.google.gson.JsonObject;

/**
 * A command the server answered with {@code success: false}, or a client-side failure
 * ({@link #CONNECTION}, {@link #TIMEOUT}). {@code errorCode} is the server's string, for example
 * {@code node_not_found} or {@code zwave_error}; for {@code zwave_error} the driver's numeric code
 * and message are kept too.
 */
public class ZWaveException extends RuntimeException {

    public static final String CONNECTION = "connection";
    public static final String TIMEOUT = "timeout";
    public static final String NODE_NOT_FOUND = "node_not_found";
    public static final String ZWAVE_ERROR = "zwave_error";
    public static final String SCHEMA_INCOMPATIBLE = "schema_incompatible";

    private final String errorCode;
    private final Integer zwaveErrorCode;
    private final JsonObject args;

    public ZWaveException(String errorCode, String message) {
        this(errorCode, message, null, null, null);
    }

    public ZWaveException(String errorCode, String message, Integer zwaveErrorCode, JsonObject args, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.zwaveErrorCode = zwaveErrorCode;
        this.args = args;
    }

    static ZWaveException fromResult(String command, JsonObject result) {
        String code = ZWaveJson.string(result, "errorCode");
        String msg = ZWaveJson.string(result, "zwaveErrorMessage");
        if (msg == null || msg.isEmpty()) {
            msg = ZWaveJson.string(result, "message");
        }
        String text = command + " failed: " + (code != null ? code : "unknown_error")
                + (msg != null && !msg.isEmpty() ? " (" + msg + ")" : "");
        return new ZWaveException(code != null ? code : "unknown_error", text,
                ZWaveJson.integer(result, "zwaveErrorCode"), ZWaveJson.object(result, "args"), null);
    }

    public String getErrorCode() {
        return errorCode;
    }

    /** The driver's ZWaveErrorCodes value when {@link #getErrorCode()} is {@code zwave_error}. */
    public Integer getZwaveErrorCode() {
        return zwaveErrorCode;
    }

    public JsonObject getArgs() {
        return args;
    }
}
