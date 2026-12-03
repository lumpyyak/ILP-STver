package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.CarrierDto;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ShipmentRegistrationService} with <b>mocked</b> repository, archive and
 * tariff client. Cover the success path, the UNRATED path, the duplicate path and the clean-up when
 * the DynamoDB write fails. The mocks are wired for you below.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class ShipmentRegistrationServiceTest {

    @Mock
    private ShipmentRepository shipments;
    @Mock
    private ManifestArchive archive;
    @Mock
    private TariffClient tariffClient;

    private ShipmentRegistrationService service;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC);

    private static final String MANIFEST_NO = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private static final String CARRIER_ID = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private static final byte[] RAW = "{\"carrierInternalNotes\":\"keep me\"}".getBytes(StandardCharsets.UTF_8);

    private static final Tariff TRF_1 = new Tariff("TRF-1", "Standard",
            new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"));
    private static final Tariff TRF_2 = new Tariff("TRF-2", "Express",
            new BigDecimal("6.00"), new BigDecimal("2.00"), new BigDecimal("0.15"));

    private static DispatchManifest manifest(ParcelDto... parcels) {
        return new DispatchManifest(MANIFEST_NO,
                new CarrierDto(CARRIER_ID, "Campus Couriers", "ops@campus-couriers.example"),
                LocalDate.parse("2026-11-20"), "EDI-01", List.of(parcels));
    }

    private static ParcelDto parcel(String code, String weight) {
        return new ParcelDto(code, new BigDecimal(weight));
    }

    @BeforeEach
    void setUp() {
        service = new ShipmentRegistrationService(shipments, archive, tariffClient, new ChargeCalculator(),
                new ManifestMapper(), clock);
    }

    @Test
    void registersArchivesAndIndexesAShipment() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(TRF_1));
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.of(TRF_2));

        ShipmentRecord record = service.register(manifest(parcel("TRF-1", "2.5"), parcel("TRF-2",
                "0.8")), RAW);

        assertThat(record.parcels()).extracting(p -> p.charge())
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("8.25"), new BigDecimal("8.74"));
        assertThat(record.parcels()).extracting(p -> p.rating()).containsOnly(Rating.RATED);
        assertThat(record.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(record.parcelCount()).isEqualTo(2);
        assertThat(record.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(record.registeredAt()).isEqualTo(clock.instant());
        assertThat(record.manifestKey())
                .isEqualTo("manifests/" + CARRIER_ID + "/" + record.shipmentRef() + ".json");

        verify(archive).archive(record.manifestKey(), RAW);          // the raw bytes, not a DTO
        ArgumentCaptor<ShipmentItem> stored = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(stored.capture());
        assertThat(stored.getValue().manifestKey()).isEqualTo(record.manifestKey());
        assertThat(stored.getValue().totalCharge()).isEqualByComparingTo("16.99");
    }

    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(TRF_1));
        when(tariffClient.findTariff("TRF-999")).thenReturn(Optional.empty());

        ShipmentRecord record = service.register(manifest(parcel("TRF-1", "2.5"), parcel("TRF-999",
                "1.0")), RAW);

        var unrated = record.parcels().get(1);
        assertThat(unrated.parcelNo()).isEqualTo(2);
        assertThat(unrated.rating()).isEqualTo(Rating.UNRATED);
        assertThat(unrated.charge()).isNull();
        assertThat(unrated.serviceName()).isNull();
        assertThat(record.parcelCount()).isEqualTo(2);                // still counted
        assertThat(record.totalCharge()).isEqualByComparingTo("8.25"); // left out of the total
        verify(shipments).put(any());                                  // still registered

    }

    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
        when(shipments.manifestExists(MANIFEST_NO)).thenReturn(true);

        assertThatThrownBy(() -> service.register(manifest(parcel("TRF-1", "2.5")), RAW))
                .isInstanceOf(DuplicateManifestException.class);

        verify(archive, never()).archive(anyString(), any());
        verify(shipments, never()).put(any());
        verifyNoInteractions(tariffClient);
    }

    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(TRF_1));
        RuntimeException dynamoDown = new RuntimeException("DynamoDB unavailable");
        doThrow(dynamoDown).when(shipments).put(any());

        assertThatThrownBy(() -> service.register(manifest(parcel("TRF-1", "2.5")), RAW))
                .isSameAs(dynamoDown);                                // original error rethrown

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(archive).archive(key.capture(), eq(RAW));
        verify(archive).remove(key.getValue());

    }

    @Test
    void unratedParcelIsLoggedWithItsNumberAndCode(CapturedOutput output) {   // R17 log assertion
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(TRF_1));
        when(tariffClient.findTariff("TRF-999")).thenReturn(Optional.empty());

        service.register(manifest(parcel("TRF-1", "2.5"), parcel("TRF-999", "1.0")), RAW);

        assertThat(output)
                .contains("parcel 2 is UNRATED (tariff code TRF-999)")
                .doesNotContain("parcel 1 is UNRATED");
    }

    @Test
    void cleanupFailureIsAttachedToTheOriginalError() {                       // TC10.2
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(TRF_1));
        RuntimeException dynamoDown = new RuntimeException("DynamoDB unavailable");
        RuntimeException s3Down = new RuntimeException("S3 unavailable");
        doThrow(dynamoDown).when(shipments).put(any());
        doThrow(s3Down).when(archive).remove(anyString());

        assertThatThrownBy(() -> service.register(manifest(parcel("TRF-1", "2.5")), RAW))
                .isSameAs(dynamoDown)
                .satisfies(e -> assertThat(e.getSuppressed()).containsExactly(s3Down));
    }

    @Test
    void failedPricingLeavesNothingInS3() {  // TC10.4, review finding F1
        when(tariffClient.findTariff("TRF-1")).thenThrow(new IllegalStateException("unexpected tariff failure"));

        assertThatThrownBy(() -> service.register(manifest(parcel("TRF-1", "2.5")), RAW))
                .hasRootCauseInstanceOf(IllegalStateException.class);

        verify(archive, never()).archive(anyString(), any());  // nothing left behind in S3
        verify(shipments, never()).put(any());
    }


}
