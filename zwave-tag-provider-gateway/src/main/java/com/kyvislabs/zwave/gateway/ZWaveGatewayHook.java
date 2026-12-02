package com.kyvislabs.zwave.gateway;

import java.util.List;

import com.inductiveautomation.ignition.common.BundleUtil;
import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.common.script.ScriptManager;
import com.inductiveautomation.ignition.gateway.config.ExtensionPoint;
import com.inductiveautomation.ignition.gateway.model.AbstractGatewayModuleHook;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gateway hook: registers the Z-Wave JS tag provider type and {@code system.zwave.*}. Not a free
 * module but Maker compatible: providers run on Maker, or while activated or in trial (see
 * {@link LicenseGate}).
 */
public class ZWaveGatewayHook extends AbstractGatewayModuleHook {

    static final String MODULE_ID = "com.kyvislabs.zwave";

    private final Logger logger = LoggerFactory.getLogger(getClass());
    /** Whether the license currently lets the module run. Guarded by {@code this}. */
    private boolean running;

    @Override
    public void setup(GatewayContext context) {
    }

    @Override
    public void startup(LicenseState activationState) {
        BundleUtil.get().addBundle(ZWaveTagProviderSettings.class);
        // The provider list renders TagProviderTypes.<typeId>.Display/.Description; without this
        // bundle the gateway shows the raw key.
        BundleUtil.get().addBundle("TagProviderTypes", getClass().getClassLoader(),
                "com/kyvislabs/zwave/gateway/TagProviderTypes");
        logger.info("Z-Wave JS Tag Provider module started.");
        applyLicense(activationState);
    }

    @Override
    public void notifyLicenseStateChanged(LicenseState licenseState) {
        super.notifyLicenseStateChanged(licenseState);
        applyLicense(licenseState);
    }

    /** Runs or stops every provider for the license (see {@link LicenseGate}). */
    private synchronized void applyLicense(LicenseState state) {
        boolean allowed = LicenseGate.allows(state);
        String what = LicenseGate.describe(state);
        LicenseGate.setLicensed(allowed);
        if (allowed && !running) {
            logger.info("Licensed ({}): Z-Wave JS providers running.", what);
        } else if (!allowed && running) {
            logger.warn("Not licensed ({}): stopping Z-Wave JS providers. {}", what, LicenseGate.STOPPED);
        } else if (!allowed) {
            logger.warn("Not licensed ({}): Z-Wave JS providers will not connect. {}", what, LicenseGate.STOPPED);
        }
        running = allowed;
        for (ZWaveTagProvider p : ZWaveProviderRegistry.all()) {
            p.licenseChanged(allowed);
        }
    }

    @Override
    public synchronized void shutdown() {
        running = false;
        LicenseGate.setLicensed(null);
        BundleUtil.get().removeBundle(ZWaveTagProviderSettings.class);
        BundleUtil.get().removeBundle("TagProviderTypes");
        logger.info("Z-Wave JS Tag Provider module stopped.");
    }

    /** {@code system.zwave.*} in gateway scope: Perspective, gateway event scripts, tag event scripts. */
    @Override
    public void initializeScriptManager(ScriptManager manager) {
        super.initializeScriptManager(manager);
        manager.addScriptModule("system.zwave", new ZWaveScriptModule());
    }

    @Override
    public List<? extends ExtensionPoint<?>> getExtensionPoints() {
        return List.of(new ZWaveTagProviderExtensionPoint());
    }

    @Override
    public boolean isFreeModule() {
        return false;
    }

    @Override
    public boolean isMakerEditionCompatible() {
        return true;
    }
}
