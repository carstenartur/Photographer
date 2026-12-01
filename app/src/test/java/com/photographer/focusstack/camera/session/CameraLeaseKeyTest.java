package com.photographer.focusstack.camera.session;

import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class CameraLeaseKeyTest {

    @Test void historicalCcapiBackendAliasResolvesToTheSamePhysicalLease() {
        var identities = new DefaultCameraLeaseIdentityProvider();
        var alias = new CameraProfile("legacy","Legacy"," CCAPI ","camera.local",1,3,0);
        assertThat(identities.resolve(alias)).contains(CameraLeaseKey.fromCcapiLocation("camera.local"));
        assertThat(CameraLeaseKey.fromCcapiProfile(alias)).isEqualTo(CameraLeaseKey.fromCcapiLocation("camera.local"));
    }

    @Test
    void normalizesImplicitCcapiLocationToApplicationDefaultPort() {
        CameraLeaseKey key = CameraLeaseKey.fromCcapiLocation(" Camera.Example ");

        assertThat(key.canonicalOriginForTesting())
                .isEqualTo("http://camera.example:8080");
    }

    @Test
    void discardsPathQueryFragmentAndNormalizesExplicitDefaultPort() {
        CameraLeaseKey first = CameraLeaseKey.fromCcapiLocation(
                "HTTP://Camera.Example/ccapi/ver100?debug=true#fragment");
        CameraLeaseKey second = CameraLeaseKey.fromCcapiLocation(
                "http://camera.example:80/other");

        assertThat(first).isEqualTo(second);
        assertThat(first.canonicalOriginForTesting())
                .isEqualTo("http://camera.example:80");
    }

    @Test
    void normalizesUnicodeDnsAndPunycodeAliases() {
        CameraLeaseKey unicode = CameraLeaseKey.fromCcapiLocation(
                "http://BÜCHER.example:8080/ccapi");
        CameraLeaseKey punycode = CameraLeaseKey.fromCcapiLocation(
                "http://xn--bcher-kva.example:8080");

        assertThat(unicode).isEqualTo(punycode);
        assertThat(unicode.canonicalOriginForTesting())
                .isEqualTo("http://xn--bcher-kva.example:8080");
    }

    @Test
    void normalizesAbsoluteDnsTrailingDot() {
        CameraLeaseKey absolute = CameraLeaseKey.fromCcapiLocation(
                "http://camera.example.:8080");
        CameraLeaseKey ordinary = CameraLeaseKey.fromCcapiLocation(
                "http://camera.example:8080");

        assertThat(absolute).isEqualTo(ordinary);
    }

    @Test
    void mapsDifferentProfilesForOneOriginToOnePrivateKey() {
        CameraProfile first = profile("one", "camera.example");
        CameraProfile second = profile("two", "http://CAMERA.EXAMPLE:8080/ccapi");

        assertThat(CameraLeaseKey.fromCcapiProfile(first))
                .isEqualTo(CameraLeaseKey.fromCcapiProfile(second));
    }

    @Test
    void mapsUsbProfilesToOneKeyBecauseTheFactoryScansForTheFirstCamera() {
        CameraProfile first = new CameraProfile(
                "one", "USB camera one", "canon-usb", "", 10, 30, 0.1);
        CameraProfile second = new CameraProfile(
                "two", "USB camera two", "canon-usb", "unused-host", 10, 30, 0.1);
        DefaultCameraLeaseIdentityProvider identities = new DefaultCameraLeaseIdentityProvider();

        assertThat(identities.resolve(first)).hasValueSatisfying(
                key -> assertThat(identities.resolve(second)).contains(key));
    }

    @Test
    void canonicalizesBracketedIpv6() {
        CameraLeaseKey expanded = CameraLeaseKey.fromCcapiLocation(
                "http://[2001:0db8:0:0:0:0:0:1]:8080/ccapi");
        CameraLeaseKey compressed = CameraLeaseKey.fromCcapiLocation(
                "http://[2001:db8::1]:8080");

        assertThat(expanded).isEqualTo(compressed);
        assertThat(expanded.canonicalOriginForTesting())
                .isEqualTo("http://[2001:db8:0:0:0:0:0:1]:8080");
    }

    @Test
    void rejectsCredentialBearingAndMalformedLocations() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CameraLeaseKey.fromCcapiLocation(
                        "http://user:secret@camera.example:8080"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CameraLeaseKey.fromCcapiLocation("ftp://camera.example"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CameraLeaseKey.fromCcapiLocation("http:///missing-host"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CameraLeaseKey.fromCcapiLocation(
                        "http://camera.example:not-a-port"));
    }

    @Test
    void invalidOriginNeverSurvivesInExceptionCauseChain() {
        IllegalArgumentException failure = catchThrowableOfType(
                IllegalArgumentException.class,
                () -> CameraLeaseKey.fromCcapiLocation(
                        "http://user:super-secret@[invalid-private-host"));

        assertThat(failure.getCause()).isNull();
        assertThat(failure.getMessage())
                .doesNotContain("super-secret")
                .doesNotContain("invalid-private-host")
                .doesNotContain("user");
    }

    @Test
    void publicStringNeverContainsOriginOrHost() {
        CameraLeaseKey key = CameraLeaseKey.fromCcapiLocation(
                "http://private-camera.example:8080/ccapi");

        assertThat(key.toString())
                .doesNotContain("private-camera")
                .doesNotContain("8080")
                .contains(key.redactedId());
        assertThat(key.redactedId()).matches("[0-9a-f]{16}");
    }

    private static CameraProfile profile(String id, String host) {
        return new CameraProfile(
                id, "Camera " + id, "canon-ccapi", host,
                10, 30, 0.1);
    }
}
