package com.kyvislabs.zwave.gateway;

import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.kyvislabs.zwave.client.ZWaveJson;
import com.kyvislabs.zwave.client.model.ZWaveValue;

/** Z-Wave JS metadata types to Ignition data types, and JSON values to Java values. */
final class ValueMapping {

    private ValueMapping() {
    }

    /**
     * number → Float8, or Int4 when it has {@code states} (enumerations such as Notification
     * status); boolean → Boolean; string, duration, color, buffer and arrays → String; any → from the
     * current value.
     */
    static DataType typeFor(ZWaveValue v) {
        String t = v.metadata().type();
        return switch (t) {
            case "number" -> v.metadata().states().isEmpty() ? DataType.Float8 : DataType.Int4;
            case "boolean" -> DataType.Boolean;
            case "string", "duration", "color", "buffer", "string[]", "number[]", "boolean[]" -> DataType.String;
            default -> infer(v.value());
        };
    }

    private static DataType infer(JsonElement e) {
        if (e != null && e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return DataType.Boolean;
            }
            if (p.isNumber()) {
                return DataType.Float8;
            }
        }
        return DataType.String;
    }

    /** {@code e} as a Java value for a tag of {@code type}; null for null or unconvertible values. */
    static Object convert(DataType type, JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (type == DataType.String) {
            return asString(e);
        }
        if (!e.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (type == DataType.Boolean) {
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsDouble() != 0;
            }
            return Boolean.parseBoolean(p.getAsString());
        }
        double d;
        if (p.isNumber()) {
            d = p.getAsDouble();
        } else if (p.isBoolean()) {
            d = p.getAsBoolean() ? 1 : 0;
        } else {
            try {
                d = Double.parseDouble(p.getAsString());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        if (type == DataType.Int4) {
            return (int) Math.round(d);
        }
        if (type == DataType.Int8) {
            return Math.round(d);
        }
        return d;
    }

    /** Strings as-is, numbers and booleans as text, a duration as "5 seconds", anything else as JSON. */
    static String asString(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (e.isJsonPrimitive()) {
            return e.getAsString();
        }
        if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.size() == 2 && o.has("value") && o.has("unit")) {
                String unit = ZWaveJson.string(o, "unit");
                return ZWaveJson.string(o, "value") + (unit != null ? " " + unit : "");
            }
        }
        return e.toString();
    }

    /**
     * Converts a value written to a tag into the JSON {@code node.set_value} expects, following the
     * value's metadata type. Numbers are range-checked against min/max; a value with {@code states}
     * also accepts a state label ("on", "Water leak detected", case-insensitive). Throws
     * IllegalArgumentException when the value can't be converted or is out of range.
     */
    static JsonElement toJson(ZWaveValue v, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("null can't be written");
        }
        var m = v.metadata();
        switch (m.type()) {
            case "number" -> {
                double d = toNumber(value, m.states());
                if (m.min() != null && d < m.min() || m.max() != null && d > m.max()) {
                    throw new IllegalArgumentException(d + " is outside " + m.min() + ".." + m.max());
                }
                boolean manual = ZWaveJson.bool(m.raw(), "allowManualEntry", true);
                if (!m.states().isEmpty() && !manual && !m.states().containsKey(numberKey(d))) {
                    throw new IllegalArgumentException(d + " is not one of " + m.states().keySet());
                }
                return numberJson(d);
            }
            case "boolean" -> {
                return new JsonPrimitive(toBoolean(value));
            }
            case "duration" -> {
                if (value instanceof Number n) {
                    JsonObject o = new JsonObject();
                    o.add("value", numberJson(n.doubleValue()));
                    o.addProperty("unit", "seconds");
                    return o;
                }
                return new JsonPrimitive(value.toString());
            }
            case "string", "color" -> {
                return new JsonPrimitive(value.toString());
            }
            default -> {
                if (value instanceof Boolean b) {
                    return new JsonPrimitive(b);
                }
                if (value instanceof Number n) {
                    return numberJson(n.doubleValue());
                }
                return new JsonPrimitive(value.toString());
            }
        }
    }

    private static double toNumber(Object value, Map<String, String> states) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        String s = value.toString().strip();
        for (Map.Entry<String, String> e : states.entrySet()) {
            if (e.getValue().equalsIgnoreCase(s)) {
                return Double.parseDouble(e.getKey());
            }
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("'" + s + "' is not a number"
                    + (states.isEmpty() ? "" : " or one of " + states.values()));
        }
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.doubleValue() != 0;
        }
        return switch (value.toString().strip().toLowerCase(Locale.ROOT)) {
            case "true", "on", "1", "yes" -> true;
            case "false", "off", "0", "no" -> false;
            default -> throw new IllegalArgumentException("'" + value + "' is not a boolean");
        };
    }

    private static JsonPrimitive numberJson(double d) {
        return d == Math.rint(d) && Math.abs(d) < 9.0e15 ? new JsonPrimitive((long) d) : new JsonPrimitive(d);
    }

    private static String numberKey(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }
}
