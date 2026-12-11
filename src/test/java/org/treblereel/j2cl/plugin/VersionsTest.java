package org.treblereel.j2cl.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionsTest {

    @Test
    void versionsAreFilledIn() {
        assertTrue(Versions.J2CL_VERSION.startsWith("v"), Versions.J2CL_VERSION);
        assertTrue(Versions.CLOSURE_VERSION.startsWith("v"), Versions.CLOSURE_VERSION);
        assertFalse(Versions.PLUGIN_VERSION.isBlank());
        assertFalse(Versions.PLUGIN_VERSION.contains("${"));
    }
}
