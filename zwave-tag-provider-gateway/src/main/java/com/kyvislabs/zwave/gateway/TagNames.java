package com.kyvislabs.zwave.gateway;

import com.kyvislabs.zwave.client.model.ZWaveValue;

/**
 * Tag names and paths. The tree is keyed by node id ({@code Nodes/22/…}) so renaming a node in
 * zwave-js-ui never moves its tags; value paths are
 * {@code <commandClassName>/<endpoint>/<propertyName>[/<propertyKeyName>]}.
 */
final class TagNames {

    static final String SERVER = "Server";
    static final String NODES = "Nodes";
    static final String INFO = "Info";
    /** Suffix of the companion string tag carrying a value's {@code states} label. */
    static final String LABEL_SUFFIX = "_Label";
    /** Name a value takes when its path is also a folder (a property with and without keys). */
    static final String VALUE_LEAF = "_value";

    private TagNames() {
    }

    /**
     * Makes {@code raw} a legal, readable tag name: letters, digits, spaces and {@code _ - ( )} are
     * kept; anything else becomes {@code _}. Ignition's TagPathParser also rejects {@code , # + % &}
     * and symbols such as {@code °}; it accepts {@code ' $ * : ?}, but those are awkward in
     * expressions, so they are replaced too. Never empty.
     */
    static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "_";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        raw.strip().codePoints().forEach(cp -> {
            boolean ok = Character.isLetterOrDigit(cp) || " _-()".indexOf(cp) >= 0;
            if (ok) {
                sb.appendCodePoint(cp);
            } else if (sb.length() == 0 || sb.charAt(sb.length() - 1) != '_') {
                sb.append('_');
            }
        });
        String s = sb.toString().replaceAll(" {2,}", " ").strip();
        if (s.isEmpty()) {
            return "_";
        }
        int first = s.codePointAt(0);
        if (!Character.isLetterOrDigit(first) && first != '_') {
            s = "_" + s;
        }
        return s;
    }

    static String node(int nodeId) {
        return NODES + "/" + nodeId;
    }

    static String info(int nodeId, String name) {
        return node(nodeId) + "/" + INFO + "/" + name;
    }

    static String server(String name) {
        return SERVER + "/" + name;
    }

    /** The value's path relative to its node folder, before collision handling. */
    static String valuePath(ZWaveValue v) {
        var id = v.id();
        String cc = sanitize(v.commandClassName() != null ? v.commandClassName() : "CC " + id.commandClass());
        String prop = sanitize(v.propertyName() != null ? v.propertyName() : id.property().getAsString());
        StringBuilder sb = new StringBuilder(cc).append('/').append(id.endpoint()).append('/').append(prop);
        if (id.propertyKey() != null) {
            sb.append('/').append(sanitize(v.propertyKeyName() != null
                    ? v.propertyKeyName() : id.propertyKey().getAsString()));
        }
        return sb.toString();
    }
}
