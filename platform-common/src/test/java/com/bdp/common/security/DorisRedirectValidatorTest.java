package com.bdp.common.security;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DorisRedirectValidatorTest {

    @Test
    void allowsHttpsToHttpsRedirectToWhitelistedBeAndRelativeSameHostRedirect() {
        URI originalFe = URI.create("https://fe1.doris.bdp.local:8443/api/feature_db/rt_vals/_stream_load");
        List<String> allowedEndpoints = List.of(
                "fe1.doris.bdp.local:8443",
                "be1.doris.bdp.local:8440, be2.doris.bdp.local:8440",
                "https://be3.doris.bdp.local"
        );

        URI beTarget = DorisRedirectValidator.validateRedirectTarget(
                originalFe,
                "https://be2.doris.bdp.local:8440/api/feature_db/rt_vals/_stream_load",
                allowedEndpoints
        );
        assertEquals("https", beTarget.getScheme());
        assertEquals("be2.doris.bdp.local", beTarget.getHost());
        assertEquals(8440, beTarget.getPort());

        // Implicit default HTTPS port 443 normalized cleanly
        URI be3Target = DorisRedirectValidator.validateRedirectTarget(
                originalFe,
                "https://be3.doris.bdp.local:443/api/feature_db/rt_vals/_stream_load",
                allowedEndpoints
        );
        assertEquals("be3.doris.bdp.local", be3Target.getHost());

        // Relative redirect on original FE host:port allowed even with empty extra allowlist
        URI relativeTarget = DorisRedirectValidator.validateRedirectTarget(
                originalFe,
                "/api/feature_db/rt_vals/_stream_load?txn=99",
                List.of()
        );
        assertEquals("fe1.doris.bdp.local", relativeTarget.getHost());
        assertEquals(8443, relativeTarget.getPort());
    }

    @Test
    void rejectsHttpsToHttpSchemeDowngradeEvenForWhitelistedBackendHost() {
        URI originalFe = URI.create("https://fe1.doris.bdp.local:8443/api/db/tbl/_stream_load");
        List<String> allowed = List.of("be1.doris.bdp.local:8040");

        BdpException ex = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        originalFe,
                        "http://be1.doris.bdp.local:8040/api/db/tbl/_stream_load",
                        allowed
                ));
        assertEquals("DORIS_REDIRECT_SCHEME_DOWNGRADE", ex.getErrorCode());
        assertEquals(502, ex.getHttpStatus());
    }

    @Test
    void rejectsUntrustedHostUntrustedPortUserInfoAndNonHttpSchemes() {
        URI originalFe = URI.create("https://fe1.doris.bdp.local:8443/api/db/tbl/_stream_load");
        List<String> allowed = List.of("be1.doris.bdp.local:8440");

        // Untrusted host
        BdpException hostEx = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        originalFe,
                        "https://attacker.evil.example:8440/api/db/tbl/_stream_load",
                        allowed
                ));
        assertEquals("DORIS_REDIRECT_UNTRUSTED_TARGET", hostEx.getErrorCode());
        assertEquals(502, hostEx.getHttpStatus());

        // Trusted host, untrusted port
        BdpException portEx = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        originalFe,
                        "https://be1.doris.bdp.local:9999/api/db/tbl/_stream_load",
                        allowed
                ));
        assertEquals("DORIS_REDIRECT_UNTRUSTED_TARGET", portEx.getErrorCode());
        assertEquals(502, portEx.getHttpStatus());

        // Embedded userInfo spoof attempt
        BdpException userInfoEx = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        originalFe,
                        "https://token@be1.doris.bdp.local:8440/api/db/tbl/_stream_load",
                        allowed
                ));
        assertEquals("DORIS_REDIRECT_UNTRUSTED_TARGET", userInfoEx.getErrorCode());

        // Non-HTTP scheme
        BdpException fileSchemeEx = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        URI.create("http://fe1.doris.bdp.local:8030/api/db/tbl/_stream_load"),
                        "file:///etc/passwd",
                        allowed
                ));
        assertEquals("DORIS_REDIRECT_UNTRUSTED_TARGET", fileSchemeEx.getErrorCode());
    }
}
