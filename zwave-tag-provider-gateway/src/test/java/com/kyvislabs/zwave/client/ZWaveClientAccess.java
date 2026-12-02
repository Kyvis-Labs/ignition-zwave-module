package com.kyvislabs.zwave.client;

import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;

/** Test bridge to the client's package-private model update, so gateway tests apply events the same way. */
public final class ZWaveClientAccess {
    private ZWaveClientAccess() {
    }

    public static void apply(ZWaveNetwork net, ZWaveEvent e) {
        ZWaveClient.apply(net, e);
    }
}
