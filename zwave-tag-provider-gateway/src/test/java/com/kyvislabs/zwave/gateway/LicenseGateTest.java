package com.kyvislabs.zwave.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Date;

import com.inductiveautomation.ignition.common.licensing.ActivatedLicenseState;
import com.inductiveautomation.ignition.common.licensing.InvalidLicenseState;
import com.inductiveautomation.ignition.common.licensing.FreeLicenseState;
import com.inductiveautomation.ignition.common.licensing.TrialLicenseState;
import org.junit.jupiter.api.Test;

class LicenseGateTest {

    @Test
    void runsWhileActivatedOrInTrialAndStopsAfter() {
        assertTrue(LicenseGate.allows(new ActivatedLicenseState(null, null), false));
        assertTrue(LicenseGate.allows(FreeLicenseState.getSharedInstance(), false));
        assertTrue(LicenseGate.allows(new TrialLicenseState(false, new Date()), false));
        assertFalse(LicenseGate.allows(new TrialLicenseState(true, new Date()), false));
        assertFalse(LicenseGate.allows(new InvalidLicenseState("bad"), false));
        assertFalse(LicenseGate.allows(null, false));
    }

    @Test
    void makerNeedsNoLicense() {
        assertTrue(LicenseGate.allows(new TrialLicenseState(true, new Date()), true));
        assertTrue(LicenseGate.allows(new InvalidLicenseState("bad"), true));
        assertTrue(LicenseGate.allows(null, true));
    }

    @Test
    void describesTheState() {
        assertEquals("Maker Edition", LicenseGate.describe(null, true));
        assertEquals("trial expired", LicenseGate.describe(new TrialLicenseState(true, new Date()), false));
        assertEquals("Trial", LicenseGate.describe(new TrialLicenseState(false, new Date()), false));
        assertEquals("Free", LicenseGate.describe(FreeLicenseState.getSharedInstance(), false));
        assertEquals("Invalid", LicenseGate.describe(new InvalidLicenseState("bad"), false));
        assertEquals("no license state", LicenseGate.describe(null, false));
    }
}
