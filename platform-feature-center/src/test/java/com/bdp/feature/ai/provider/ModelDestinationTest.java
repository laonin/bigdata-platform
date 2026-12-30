package com.bdp.feature.ai.provider;

import org.junit.jupiter.api.Test;
import static com.bdp.feature.ai.provider.FeatureLlmProviderRouter.Destination.*;
import static com.bdp.feature.ai.provider.FeatureLlmProviderRouter.classifyEndpoint;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelDestinationTest {
    @Test
    void classifyOnlyTheFirstHopWithoutProbing() {
        assertEquals(UNKNOWN, classifyEndpoint(null));
        assertEquals(UNKNOWN, classifyEndpoint("no endpoint"));
        assertEquals(LOOPBACK, classifyEndpoint("http://127.0.0.1:5000"));
        assertEquals(LOOPBACK, classifyEndpoint("http://[::1]/v1"));
        assertEquals(MAY_LEAVE, classifyEndpoint("https://mock.invalid/127.0.0.1"));
        assertEquals(MAY_LEAVE, classifyEndpoint("https://10.0.0.1"));
    }
}
