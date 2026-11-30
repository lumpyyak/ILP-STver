package de.campusshop.dispatch.mapper;

import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.model.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ManifestMapperTest {

    private final ManifestMapper mapper = new ManifestMapper();

    private static final Tariff TRF_1 = new Tariff("TRF-1", "Standard",
            new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"));

    private static final ShipmentItem ITEM = new ShipmentItem(
            "1f2e3d4c-5b6a-4789-8abc-def012345678",
            "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
            "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
            LocalDate.parse("2026-11-20"),
            Instant.parse("2026-11-20T09:15:00Z"),
            ShipmentState.REGISTERED,
            2,
            new BigDecimal("8.25"),
            "manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/1f2e3d4c-5b6a-4789-8abc-def012345678.json");

    @Test
    void mapsTheExternalTariffJsonToTheInternalModel() {
        TariffResponse response = new TariffResponse("TRF-1", "Standard",
                new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"), 2);

        Tariff tariff = mapper.toTariff(response);

        assertThat(tariff).isEqualTo(TRF_1);
    }

    @Test
    void ratedParcelCarriesTheTariffFields() {
        ParcelCharge charge = mapper.toParcelCharge(
                new RatedParcel(1, "TRF-1", new BigDecimal("2.5"), TRF_1, new BigDecimal("8.25")));

        assertThat(charge.parcelNo()).isEqualTo(1);
        assertThat(charge.tariffCode()).isEqualTo("TRF-1");
        assertThat(charge.serviceName()).isEqualTo("Standard");
        assertThat(charge.weightKg()).isEqualByComparingTo("2.5");
        assertThat(charge.baseFee()).isEqualByComparingTo("4.50");
        assertThat(charge.pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(charge.fuelSurchargeRate()).isEqualByComparingTo("0.10");
        assertThat(charge.charge()).isEqualByComparingTo("8.25");
        assertThat(charge.rating()).isEqualTo(Rating.RATED);
    }

    @Test
    void unratedParcelKeepsItsIdentityButHasNoTariffFields() {
        ParcelCharge charge = mapper.toParcelCharge(
                new RatedParcel(2, "TRF-350", new BigDecimal("1.0"), null, null));

        assertThat(charge.parcelNo()).isEqualTo(2);
        assertThat(charge.tariffCode()).isEqualTo("TRF-350");
        assertThat(charge.weightKg()).isEqualByComparingTo("1.0");
        assertThat(charge.rating()).isEqualTo(Rating.UNRATED);
        assertThat(charge.serviceName()).isNull();
        assertThat(charge.baseFee()).isNull();
        assertThat(charge.pricePerKg()).isNull();
        assertThat(charge.fuelSurchargeRate()).isNull();
        assertThat(charge.charge()).isNull();
    }

    @Test
    void recordCopiesTheItemAndKeepsParcelOrder() {
        List<RatedParcel> parcels = List.of(
                new RatedParcel(1, "TRF-1", new BigDecimal("2.5"), TRF_1, new BigDecimal("8.25")),
                new RatedParcel(2, "TRF-350", new BigDecimal("1.0"), null, null));

        ShipmentRecord record = mapper.toRecord(ITEM, parcels);

        assertThat(record.shipmentRef()).isEqualTo(ITEM.shipmentRef());
        assertThat(record.manifestNo()).isEqualTo(ITEM.manifestNo());
        assertThat(record.carrierId()).isEqualTo(ITEM.carrierId());
        assertThat(record.dispatchDate()).isEqualTo(ITEM.dispatchDate());
        assertThat(record.registeredAt()).isEqualTo(ITEM.registeredAt());
        assertThat(record.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(record.parcelCount()).isEqualTo(2);
        assertThat(record.totalCharge()).isEqualByComparingTo("8.25");
        assertThat(record.manifestKey()).isEqualTo(ITEM.manifestKey());
        assertThat(record.parcels()).extracting(ParcelCharge::parcelNo).containsExactly(1, 2);
        assertThat(record.parcels()).extracting(ParcelCharge::rating)
                .containsExactly(Rating.RATED, Rating.UNRATED);
    }

    @Test
    void summaryHasExactlyTheStoredAttributes() {
        ShipmentSummary summary = mapper.toSummary(ITEM);

        assertThat(summary).usingRecursiveComparison().isEqualTo(ITEM);
    }
}
