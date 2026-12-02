package com.kyvislabs.zwave.client;

import java.time.Instant;
import java.time.format.DateTimeParseException;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Shared gson instance and null-tolerant accessors. Missing and JSON-null fields read as null. */
public final class ZWaveJson {

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private ZWaveJson() {
    }

    public static Gson gson() {
        return GSON;
    }

    /** The field, or null when it is absent or JSON null. */
    public static JsonElement element(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e;
    }

    public static JsonObject object(JsonObject o, String key) {
        JsonElement e = element(o, key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    public static String string(JsonObject o, String key) {
        JsonElement e = element(o, key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    public static Integer integer(JsonObject o, String key) {
        JsonElement e = element(o, key);
        return isNumber(e) ? e.getAsInt() : null;
    }

    public static int integer(JsonObject o, String key, int fallback) {
        Integer v = integer(o, key);
        return v != null ? v : fallback;
    }

    public static Long longValue(JsonObject o, String key) {
        JsonElement e = element(o, key);
        return isNumber(e) ? e.getAsLong() : null;
    }

    public static Double decimal(JsonObject o, String key) {
        JsonElement e = element(o, key);
        return isNumber(e) ? e.getAsDouble() : null;
    }

    public static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement e = element(o, key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : fallback;
    }

    /** An ISO-8601 string or epoch milliseconds, or null. */
    public static Instant instant(JsonObject o, String key) {
        JsonElement e = element(o, key);
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        if (e.getAsJsonPrimitive().isNumber()) {
            return Instant.ofEpochMilli(e.getAsLong());
        }
        try {
            return Instant.parse(e.getAsString());
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    static boolean isNumber(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber();
    }

    /**
     * Rewrites an integral JSON number as a {@code long} primitive. Gson's parsed numbers and
     * constructed ones hash differently, so ids built in code would otherwise miss map keys built
     * from the wire.
     */
    public static JsonElement canonical(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (isNumber(e)) {
            double d = e.getAsDouble();
            if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 9.0e15) {
                return new JsonPrimitive(e.getAsLong());
            }
            return new JsonPrimitive(d);
        }
        return e;
    }
}
