package com.kyvislabs.zwave.gateway;

import com.inductiveautomation.ignition.common.licensing.LicenseMode;
import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.common.model.PlatformEdition;

/**
 * Whether the module may run. It is not a free module: on Standard, Edge and Cloud it runs while
 * activated or during the gateway's trial, and stops when the trial expires or the license is
 * invalid. Maker Edition needs no license.
 *
 * <p>The hook sets {@link #setLicensed}; providers read {@link #licensed()} when they start, and the
 * hook pauses or resumes running providers when the state changes.
 */
final class LicenseGate {

    static final String STOPPED = "Z-Wave JS Tag Provider module is not licensed: activate a license or reset the trial.";

    /**
     * Null until the hook has evaluated the license. The platform starts providers before the
     * hook's startup, so a provider that sees null waits quietly for the hook's decision.
     */
    private static volatile Boolean licensed;

    private LicenseGate() {
    }

    /** True or false once evaluated; null while the module hasn't checked yet. */
    static Boolean licensed() {
        return licensed;
    }

    static void setLicensed(Boolean allowed) {
        licensed = allowed;
    }

    static boolean allows(LicenseState state) {
        return allows(state, PlatformEdition.isMaker());
    }

    static boolean allows(LicenseState state, boolean maker) {
        if (maker) {
            return true;
        }
        if (state == null || state.getLicenseMode() == null) {
            return false;
        }
        return switch (state.getLicenseMode()) {
            case Activated, Free -> true;
            case Trial -> !state.isTrialExpired();
            case Invalid -> false;
        };
    }

    static String describe(LicenseState state) {
        return describe(state, PlatformEdition.isMaker());
    }

    static String describe(LicenseState state, boolean maker) {
        if (maker) {
            return "Maker Edition";
        }
        if (state == null || state.getLicenseMode() == null) {
            return "no license state";
        }
        LicenseMode mode = state.getLicenseMode();
        return mode == LicenseMode.Trial && state.isTrialExpired() ? "trial expired" : mode.toString();
    }
}
