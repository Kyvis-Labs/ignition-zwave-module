package com.kyvislabs.zwave.client.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/**
 * One value of a node, immutable. {@code value} is never Java null: an absent value is
 * {@link JsonNull#INSTANCE}. The names are the server's display names (propertyKeyName can be null
 * even when propertyKey is set, for example on Configuration bitmask parameters).
 */
public record ZWaveValue(ValueId id, String commandClassName, String propertyName, String propertyKeyName,
                         int ccVersion, ValueMetadata metadata, JsonElement value) {

    public ZWaveValue {
        if (value == null) {
            value = JsonNull.INSTANCE;
        }
        if (metadata == null) {
            metadata = ValueMetadata.EMPTY;
        }
    }

    /** From a value in a node's {@code values} array in the state dump. */
    public static ZWaveValue fromState(JsonObject o) {
        return new ZWaveValue(
                ValueId.fromJson(o),
                ZWaveJson.string(o, "commandClassName"),
                ZWaveJson.string(o, "propertyName"),
                ZWaveJson.string(o, "propertyKeyName"),
                ZWaveJson.integer(o, "ccVersion", 0),
                new ValueMetadata(ZWaveJson.object(o, "metadata")),
                o.get("value"));
    }

    public ZWaveValue withValue(JsonElement newValue) {
        return new ZWaveValue(id, commandClassName, propertyName, propertyKeyName, ccVersion, metadata, newValue);
    }

    public ZWaveValue withMetadata(ValueMetadata newMetadata) {
        return new ZWaveValue(id, commandClassName, propertyName, propertyKeyName, ccVersion, newMetadata, value);
    }

    /** The {@code states} label for the current value, or null. */
    public String stateLabel() {
        return metadata.stateLabel(value);
    }
}
