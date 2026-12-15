package org.client.scrcpy;

import com.genymobile.scrcpy.Options;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MirrorProfileTest {
    @Test
    public void newSessionAllowsControlAndLeavesScreenPowerAlone() {
        MirrorProfile profile = new MirrorProfile("device-1", "Pixel");
        Options options = optionsFor(profile);

        assertTrue(options.getControl());
        assertFalse(options.getPowerOffScreenOnClose());
    }

    @Test
    public void viewOnlyDoesNotReuseControlArguments() {
        MirrorProfile profile = new MirrorProfile("device-1", "Pixel");
        profile.viewOnly = true;
        profile.arguments = "control=true power_off_on_close=true stay_awake=true show_touches=true";
        Options options = optionsFor(profile);

        assertTrue(options.getVideo());
        assertFalse(options.getControl());
        assertFalse(options.getPowerOffScreenOnClose());
        assertFalse(options.getStayAwake());
        assertFalse(options.getShowTouches());
    }

    @Test
    public void controlModeAndVideoSizeTakePrecedenceOverCustomArguments() {
        MirrorProfile profile = new MirrorProfile("device-1", "Pixel");
        profile.viewOnly = false;
        profile.size = 1280;
        profile.bitrate = 2_000_000;
        profile.arguments = "control=false video=false max_size=640 power_off_on_close=false";
        Options options = optionsFor(profile);

        assertTrue(options.getControl());
        assertTrue(options.getVideo());
        assertEquals(1280, options.getMaxSize());
        assertEquals(2_000_000, options.getVideoBitRate());
        assertFalse(options.getPowerOffScreenOnClose());
    }

    @Test
    public void normalizesManagerHostnamesAndIpv6() {
        assertEquals("localhost:50051", MirrorProfile.managerAddress(" localhost:50051 "));
        assertEquals("manager.example:443", MirrorProfile.managerAddress("manager.example"));
        assertEquals("[2001:db8::1]:50051", MirrorProfile.managerAddress("[2001:db8::1]:50051"));
    }

    @Test
    public void rejectsInvalidManagerAddresses() {
        assertEquals("", MirrorProfile.managerAddress(""));
        assertEquals("", MirrorProfile.managerAddress("manager.example:"));
        assertEquals("", MirrorProfile.managerAddress("manager.example:65536"));
        assertEquals("", MirrorProfile.managerAddress("https://manager.example"));
        assertEquals("", MirrorProfile.managerAddress("manager.example/path"));
    }

    private Options optionsFor(MirrorProfile profile) {
        return Options.parse(profile.serverArguments(1080, 2400, 420).toArray(new String[0]));
    }
}
