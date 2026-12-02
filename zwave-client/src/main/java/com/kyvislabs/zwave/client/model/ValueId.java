package com.kyvislabs.zwave.client.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kyvislabs.zwave.client.ZWaveJson;

/**
 * A Z-Wave JS ValueID. {@code property} and {@code propertyKey} can be strings or numbers (for
 * example Configuration parameter 65, key 1), so they stay JSON. Integral numbers are normalised so
 * ids built in code equal ids parsed from the wire. {@code propertyKey} is null when absent.
 */
public record ValueId(int commandClass, int endpoint, JsonElement property, JsonElement propertyKey) {

    public ValueId {
        property = ZWaveJson.canonical(property);
        propertyKey = ZWaveJson.canonical(propertyKey);
        if (property == null) {
            throw new IllegalArgumentException("property is required");
        }
    }

    public static ValueId of(int commandClass, int endpoint, String property) {
        return new ValueId(commandClass, endpoint, new JsonPrimitive(property), null);
    }

    public static ValueId of(int commandClass, int endpoint, String property, String propertyKey) {
        return new ValueId(commandClass, endpoint, new JsonPrimitive(property),
                propertyKey == null ? null : new JsonPrimitive(propertyKey));
    }

    /** Reads commandClass, endpoint (default 0), property and propertyKey from a value or event args. */
    public static ValueId fromJson(JsonObject o) {
        return new ValueId(
                ZWaveJson.integer(o, "commandClass", -1),
                ZWaveJson.integer(o, "endpoint", 0),
                ZWaveJson.element(o, "property"),
                ZWaveJson.element(o, "propertyKey"));
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("commandClass", commandClass);
        o.addProperty("endpoint", endpoint);
        o.add("property", property);
        if (propertyKey != null) {
            o.add("propertyKey", propertyKey);
        }
        return o;
    }

    /** Z-Wave JS's own string form: {@code 113-0-Water Alarm-Sensor status}. */
    @Override
    public String toString() {
        return commandClass + "-" + endpoint + "-" + property.getAsString()
                + (propertyKey != null ? "-" + propertyKey.getAsString() : "");
    }
}
