package com.kyvislabs.zwave.gateway;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;

import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.DefaultValue;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Description;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.FormCategory;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.FormField;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Label;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Required;
import com.inductiveautomation.ignition.gateway.web.nav.FormFieldType;

/**
 * Settings for a Z-Wave JS tag provider. Every field carries an explicit {@code @FormField}: a
 * missing one crashes the 8.3.10 config form in the browser with nothing logged server-side.
 * Boxed types so a field missing from stored config reads as null and gets its default here.
 */
public record ZWaveTagProviderSettings(
        @FormCategory("CONNECTION")
        @Label("Server URL")
        @FormField(FormFieldType.TEXT)
        @DefaultValue("ws://localhost:3000")
        @Required
        @Description("Z-Wave JS Server websocket URL, as enabled in zwave-js-ui under Settings → "
                + "Home Assistant → WS Server (e.g. ws://192.168.1.10:3000).")
        String serverUrl,

        @FormCategory("TAGS")
        @Label("Nodes")
        @FormField(FormFieldType.TEXT)
        @Description("Optional comma-separated node ids to expose (e.g. 5,12,22). Blank exposes every node.")
        String includeNodes,

        @FormCategory("TAGS")
        @Label("Include Configuration Values")
        @FormField(FormFieldType.CHECKBOX)
        @DefaultValue("false")
        @Description("Also expose Configuration CC parameters. Off by default: they are numerous and "
                + "admin data that belongs in zwave-js-ui.")
        Boolean includeConfigurationValues,

        @FormCategory("TAGS")
        @Label("Include Statistics")
        @FormField(FormFieldType.CHECKBOX)
        @DefaultValue("true")
        @Description("Expose the driver's statistics: per node under Statistics/ (commands sent and "
                + "received, dropped, timeouts, RTT, RSSI, route) and the controller's under Server/Statistics/.")
        Boolean includeStatistics,

        @FormCategory("HEALTH")
        @Label("Overdue Margin (minutes)")
        @FormField(FormFieldType.NUMBER)
        @DefaultValue("60")
        @Description("A battery node is Overdue when it has not been heard for twice its wake-up "
                + "interval plus this margin.")
        Integer overdueMarginMinutes,

        @FormCategory("HEALTH")
        @Label("Overdue Without Wake-Up Interval (hours)")
        @FormField(FormFieldType.NUMBER)
        @DefaultValue("24")
        @Description("Allowed silence for battery nodes that have no usable wake-up interval.")
        Integer overdueFallbackHours
) {
    public static final String DEFAULT_URL = "ws://localhost:3000";

    public static final ZWaveTagProviderSettings DEFAULT =
            new ZWaveTagProviderSettings(DEFAULT_URL, "", false, true, 60, 24);

    public ZWaveTagProviderSettings {
        if (serverUrl == null || serverUrl.isBlank()) {
            serverUrl = DEFAULT_URL;
        }
        serverUrl = serverUrl.strip();
        if (includeNodes == null) {
            includeNodes = "";
        }
        if (includeConfigurationValues == null) {
            includeConfigurationValues = false;
        }
        if (includeStatistics == null) {
            includeStatistics = true;
        }
        if (overdueMarginMinutes == null || overdueMarginMinutes < 0) {
            overdueMarginMinutes = 60;
        }
        if (overdueFallbackHours == null || overdueFallbackHours <= 0) {
            overdueFallbackHours = 24;
        }
    }

    /** The node ids from {@link #includeNodes()}; empty means all. Throws on a non-number. */
    Set<Integer> nodeIds() {
        Set<Integer> ids = new TreeSet<>();
        for (String part : includeNodes.split("[,\\s]+")) {
            if (!part.isBlank()) {
                ids.add(Integer.parseInt(part.strip()));
            }
        }
        return ids;
    }

    NetworkProjector.Options projectorOptions() {
        return new NetworkProjector.Options(serverUrl, includeConfigurationValues, nodeIds(),
                Duration.ofMinutes(overdueMarginMinutes), Duration.ofHours(overdueFallbackHours), includeStatistics);
    }
}
