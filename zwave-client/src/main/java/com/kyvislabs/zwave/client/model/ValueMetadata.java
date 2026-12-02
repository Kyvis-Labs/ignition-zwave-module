package com.kyvislabs.zwave.client.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/**
 * Value metadata. {@code type} is one of number, boolean, string, string[], number[], boolean[],
 * duration, color, buffer or any. {@code readable} and {@code writeable} default to true, as in
 * Z-Wave JS.
 */
public final class ValueMetadata {

    public static final ValueMetadata EMPTY = new ValueMetadata(new JsonObject());

    private final JsonObject raw;
    private final Map<String, String> states;

    public ValueMetadata(JsonObject raw) {
        this.raw = raw != null ? raw : new JsonObject();
        JsonObject s = ZWaveJson.object(this.raw, "states");
        if (s == null || s.size() == 0) {
            states = Map.of();
        } else {
            Map<String, String> m = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : s.entrySet()) {
                m.put(e.getKey(), e.getValue().isJsonNull() ? "" : e.getValue().getAsString());
            }
            states = Collections.unmodifiableMap(m);
        }
    }

    public String type() {
        String t = ZWaveJson.string(raw, "type");
        return t != null ? t : "any";
    }

    public boolean readable() {
        return ZWaveJson.bool(raw, "readable", true);
    }

    public boolean writeable() {
        return ZWaveJson.bool(raw, "writeable", true);
    }

    public String label() {
        return ZWaveJson.string(raw, "label");
    }

    public String description() {
        return ZWaveJson.string(raw, "description");
    }

    public String unit() {
        return ZWaveJson.string(raw, "unit");
    }

    public Double min() {
        return ZWaveJson.decimal(raw, "min");
    }

    public Double max() {
        return ZWaveJson.decimal(raw, "max");
    }

    /** Value-to-label map, keyed by the value's string form ({@code "0"} → {@code "idle"}). Empty if none. */
    public Map<String, String> states() {
        return states;
    }

    /** The label for {@code value} from {@link #states()}, or null. */
    public String stateLabel(JsonElement value) {
        if (value == null || value.isJsonNull() || states.isEmpty() || !value.isJsonPrimitive()) {
            return null;
        }
        JsonElement c = ZWaveJson.canonical(value);
        return states.get(c.getAsString());
    }

    public JsonObject raw() {
        return raw;
    }

    @Override
    public String toString() {
        return raw.toString();
    }
}
