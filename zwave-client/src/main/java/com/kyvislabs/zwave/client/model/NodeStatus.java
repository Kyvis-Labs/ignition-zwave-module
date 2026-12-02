package com.kyvislabs.zwave.client.model;

/** Z-Wave JS NodeStatus. Codes match the driver's enum. */
public enum NodeStatus {
    UNKNOWN(0, "Unknown"),
    ASLEEP(1, "Asleep"),
    AWAKE(2, "Awake"),
    DEAD(3, "Dead"),
    ALIVE(4, "Alive");

    private final int code;
    private final String label;

    NodeStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int code() {
        return code;
    }

    public String label() {
        return label;
    }

    public static NodeStatus fromCode(Integer code) {
        if (code != null) {
            for (NodeStatus s : values()) {
                if (s.code == code) {
                    return s;
                }
            }
        }
        return UNKNOWN;
    }
}
