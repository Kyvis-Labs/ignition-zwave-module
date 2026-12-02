package com.kyvislabs.zwave.client.model;

import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/** The {@code version} message the server sends first on every connection. */
public record ServerVersion(String driverVersion, String serverVersion, long homeId,
                            int minSchemaVersion, int maxSchemaVersion) {

    public static ServerVersion fromJson(JsonObject o) {
        Long homeId = ZWaveJson.longValue(o, "homeId");
        return new ServerVersion(
                ZWaveJson.string(o, "driverVersion"),
                ZWaveJson.string(o, "serverVersion"),
                homeId != null ? homeId : 0L,
                ZWaveJson.integer(o, "minSchemaVersion", 0),
                ZWaveJson.integer(o, "maxSchemaVersion", 0));
    }

    public String homeIdHex() {
        return String.format("0x%08x", homeId);
    }
}
