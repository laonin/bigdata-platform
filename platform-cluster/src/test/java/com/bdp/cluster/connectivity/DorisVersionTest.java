package com.bdp.cluster.connectivity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DorisVersionTest {
    @Test
    void keepTheBuildWhenItFitsAndTheReleaseForLongBuilds() {
        assertEquals("4.2.0-rc06-2eed2654dac",
                LiveClusterPhysicalProber.dorisVersion("doris version doris-4.2.0-rc06-2eed2654dac"));
        assertEquals("4.2.0", LiveClusterPhysicalProber.dorisVersion("DORIS VERSION doris-4.2.0-rc06-" + "a".repeat(40)));
        assertEquals("3.1.5", LiveClusterPhysicalProber.dorisVersion(" 3.1.5 "));
        assertEquals("a".repeat(32), LiveClusterPhysicalProber.dorisVersion("a".repeat(32)));
    }

    @Test
    void unrecognisedLongBannerOrAbsentVersionDoesNotOverrideTheDefault() {
        assertNull(LiveClusterPhysicalProber.dorisVersion(null));
        assertNull(LiveClusterPhysicalProber.dorisVersion("  "));
        assertNull(LiveClusterPhysicalProber.dorisVersion("some custom server ".repeat(3)));
        assertNull(LiveClusterPhysicalProber.dorisVersion("9".repeat(33) + ".2.0-build"));
    }
}
