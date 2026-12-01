package de.campusshop.dispatch.service;

import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.exception.ManifestValidationException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * R2: parsing and validation of the raw manifest. Category partition over the fields (P&Y ch11).
 * Uses Spring's default JSON settings, so unknown fields are ignored as in the running service.
 */
class ManifestReaderTest {

    private final ManifestReader reader = new ManifestReader(
            Jackson2ObjectMapperBuilder.json().build(),
            Validation.buildDefaultValidatorFactory().getValidator());

    private static final String CARRIER_ID = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private static final String GOOD_CARRIER =
            "{ \"carrierId\": \"" + CARRIER_ID + "\", \"name\": \"Campus Couriers\", "
                    + "\"contactEmail\": \"ops@campus-couriers.example\" }";
    private static final String BAD_EMAIL_CARRIER =
            "{ \"carrierId\": \"" + CARRIER_ID + "\", \"contactEmail\": \"not-an-email\" }";
    private static final String TWO_PARCELS =
            "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 2.5 }, { \"tariffCode\": \"TRF-2\", \"weightKg\": 0.8 } ]";

    private static byte[] json(String manifestNo, String carrier, String dispatchDate, String parcels) {
        return """
                { "manifestNo": "%s", "carrier": %s, "dispatchDate": "%s",
                  "parcels": %s, "carrierInternalNotes": "ignored by the DTO" }
                """.formatted(manifestNo, carrier, dispatchDate, parcels)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String oneParcel(String weight) {
        return "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": " + weight + " } ]";
    }

    @Test
    void validManifestIsParsedAndUnknownFieldsIgnored() throws Exception {
        DispatchManifest manifest = reader.read(json("M-1", GOOD_CARRIER, "2026-11-20", TWO_PARCELS));

        assertThat(manifest.manifestNo()).isEqualTo("M-1");
        assertThat(manifest.carrier().carrierId()).isEqualTo(CARRIER_ID);
        assertThat(manifest.dispatchDate()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(manifest.parcels()).hasSize(2);
        assertThat(manifest.parcels().get(1).weightKg()).isEqualByComparingTo("0.8");
    }

    @Test
    void blankManifestNoIsRejected() {                       // TC2.3
        assertThatThrownBy(() -> reader.read(json("   ", GOOD_CARRIER, "2026-11-20", TWO_PARCELS)))
                .isInstanceOfSatisfying(ManifestValidationException.class, e ->
                        assertThat(e.violations()).singleElement().asString().startsWith("manifestNo:"));
    }

    @Test
    void wrongTypeDispatchDateIsRejected() {                 // TC2.4
        assertThatThrownBy(() -> reader.read(json("M-1", GOOD_CARRIER, "20-11-2026", TWO_PARCELS)))
                .isInstanceOf(MismatchedInputException.class);
    }

    @Test
    void negativeWeightIsRejected() {                        // TC2.5, invalid side of the boundary
        assertThatThrownBy(() -> reader.read(json("M-1", GOOD_CARRIER, "2026-11-20", oneParcel("-1"))))
                .isInstanceOfSatisfying(ManifestValidationException.class, e ->
                        assertThat(e.violations()).singleElement().asString().startsWith("parcels[0].weightKg:"));
    }

    @Test
    void tinyPositiveWeightIsAccepted() throws Exception {   // TC2.5, valid side of the boundary
        DispatchManifest manifest = reader.read(json("M-1", GOOD_CARRIER, "2026-11-20", oneParcel("0.0001")));

        assertThat(manifest.parcels().get(0).weightKg()).isEqualByComparingTo("0.0001");
    }

    @Test
    void nullParcelIsRejected() {                            // TC2.6
        assertThatThrownBy(() -> reader.read(json("M-1", GOOD_CARRIER, "2026-11-20", "[ null ]")))
                .isInstanceOfSatisfying(ManifestValidationException.class, e ->
                        assertThat(e.violations()).anySatisfy(v -> assertThat(v).startsWith("parcels[0]")));
    }

    @Test
    void severalViolationsAreAllReportedInSortedOrder() {    // TC2.7
        assertThatThrownBy(() -> reader.read(json("   ", BAD_EMAIL_CARRIER, "2026-11-20", TWO_PARCELS)))
                .isInstanceOfSatisfying(ManifestValidationException.class, e ->
                        assertThat(e.violations()).satisfiesExactly(
                                v -> assertThat(v).startsWith("carrier.contactEmail:"),
                                v -> assertThat(v).startsWith("manifestNo:")));
    }

    private void assertCarrierIdRejected(String carrierId) {
        String carrier = "{ \"carrierId\": \"" + carrierId + "\", \"contactEmail\": \"ops@campus-couriers.example\" }";

        assertThatThrownBy(() -> reader.read(json("M-1", carrier, "2026-11-20", TWO_PARCELS)))
                .isInstanceOfSatisfying(ManifestValidationException.class, e ->
                        assertThat(e.violations()).anySatisfy(v -> assertThat(v).startsWith("carrier.carrierId:")));
    }

    @Test
    void pathTraversalCarrierIdIsRejected() {          // TC15.1
        assertCarrierIdRejected("../evil");
    }

    @Test
    void carrierIdWithSlashIsRejected() {              // TC15.2
        assertCarrierIdRejected("a/b");
    }

    @Test
    void carrierIdWithControlCharacterIsRejected() {   // TC15.3
        assertCarrierIdRejected("carrier\\u0001id");   // JSON escape -> real control character after parsing
    }

}