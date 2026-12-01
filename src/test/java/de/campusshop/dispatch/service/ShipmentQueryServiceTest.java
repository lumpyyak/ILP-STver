package de.campusshop.dispatch.service;

import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import static org.mockito.Mockito.doThrow;

/**
 * Unit tests for {@link ShipmentQueryService} with mocked repository and archive (R7, R8).
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class ShipmentQueryServiceTest {

    @Mock
    private ShipmentRepository shipments;
    @Mock
    private ManifestArchive archive;

    private ShipmentQueryService service;

    private static final String CARRIER = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

    private static ShipmentItem item(String ref, String dispatchDate) {
        return new ShipmentItem(ref, "M-" + ref, CARRIER, LocalDate.parse(dispatchDate),
                Instant.parse("2026-11-20T09:15:00Z"), ShipmentState.REGISTERED, 2,
                new BigDecimal("16.99"), "manifests/" + CARRIER + "/" + ref + ".json");
    }

    private static final ShipmentItem ITEM = item("ref-1", "2026-11-20");

    @BeforeEach
    void setUp() {
        service = new ShipmentQueryService(shipments, archive, new ManifestMapper());
    }

    @Test
    void findReturnsTheStoredShipment() {
        when(shipments.get("ref-1")).thenReturn(Optional.of(ITEM));

        ShipmentSummary summary = service.find("ref-1");

        assertThat(summary.shipmentRef()).isEqualTo("ref-1");
        assertThat(summary.carrierId()).isEqualTo(CARRIER);
        assertThat(summary.parcelCount()).isEqualTo(2);
        assertThat(summary.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(summary.manifestKey()).isEqualTo(ITEM.manifestKey());
    }

    @Test
    void findUnknownReferenceIsNotFound() {
        when(shipments.get("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.find("nope"))
                .isInstanceOf(ShipmentNotFoundException.class)
                .hasMessageContaining("nope");
    }

    @Test
    void listByCarrierKeepsTheRepositoryOrder() {
        when(shipments.listByCarrier(CARRIER))
                .thenReturn(List.of(item("older", "2026-11-18"), item("newer", "2026-11-20")));

        assertThat(service.listByCarrier(CARRIER))
                .extracting(ShipmentSummary::shipmentRef)
                .containsExactly("older", "newer");
    }

    @Test
    void listByCarrierWithNoShipmentsIsEmpty() {
        when(shipments.listByCarrier(CARRIER)).thenReturn(List.of());

        assertThat(service.listByCarrier(CARRIER)).isEmpty();
    }

    @Test
    void manifestReturnsTheArchivedBytesUnchanged() {
        byte[] raw = "{\"carrierInternalNotes\":\"keep me\"}".getBytes(StandardCharsets.UTF_8);
        when(shipments.get("ref-1")).thenReturn(Optional.of(ITEM));
        when(archive.fetch(ITEM.manifestKey())).thenReturn(Optional.of(raw));

        assertThat(service.manifest("ref-1")).isEqualTo(raw);
    }

    @Test
    void manifestMissingFromArchiveIsNotFound() {
        when(shipments.get("ref-1")).thenReturn(Optional.of(ITEM));
        when(archive.fetch(ITEM.manifestKey())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.manifest("ref-1"))
                .isInstanceOf(ShipmentNotFoundException.class);
    }

    @Test
    void deleteRemovesIndexEntryAndArchivedManifest() {
        when(shipments.get("ref-1")).thenReturn(Optional.of(ITEM));

        service.delete("ref-1");

        verify(shipments).remove("ref-1");
        verify(archive).remove(ITEM.manifestKey());
    }

    @Test
    void deleteUnknownReferenceRemovesNothing() {
        when(shipments.get("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete("nope"))
                .isInstanceOf(ShipmentNotFoundException.class);
        verify(shipments, never()).remove(anyString());
        verifyNoInteractions(archive);
    }

    @Test
    void failedArchiveRemovalLeavesTheShipmentInPlace(CapturedOutput output) {
        when(shipments.get("ref-1")).thenReturn(Optional.of(ITEM));
        RuntimeException s3Down = new RuntimeException("S3 unavailable");
        doThrow(s3Down).when(archive).remove(ITEM.manifestKey());

        assertThatThrownBy(() -> service.delete("ref-1")).isSameAs(s3Down);

        verify(shipments, never()).remove(anyString());
        assertThat(output).contains("Could not remove archived manifest " + ITEM.manifestKey()
                + " for shipment ref-1");
    }
}