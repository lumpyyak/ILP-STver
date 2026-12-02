package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.CarrierDto;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.InMemoryManifestArchive;
import de.campusshop.dispatch.repository.InMemoryShipmentRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.RepeatedTest;


/**
 * Registration under load, using the real service with the in-memory stores:
 * R12 duplicates arriving at the same moment (TC12.1, TC12.2) and
 * R13 registration time when the tariff service hangs (TC13.2).
 */
class RegistrationUnderLoadTest {

    private static final String CARRIER_ID = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private static final byte[] RAW = "{}".getBytes(StandardCharsets.UTF_8);
    private static final Tariff TRF_1 = new Tariff("TRF-1", "Standard",
            new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"));

    private final InMemoryShipmentRepository shipments = new InMemoryShipmentRepository();
    private final AtomicInteger accepted = new AtomicInteger();     // safe to update from many threads
    private final AtomicInteger duplicates = new AtomicInteger();

    // ---------- R12: duplicates at the same moment ----------

    @RepeatedTest(50)   // TC12.1 repeated: 0 failures in 50 runs means the race rate is below about 6%
    void sameManifestSentTwentyTimesAtOnceIsRegisteredOnce() throws InterruptedException {   // TC12.1
        ShipmentRegistrationService service = serviceWith(slowButWorkingTariffs());
        List<DispatchManifest> sameManifest = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            sameManifest.add(manifest("M-RACE", 1));
        }

        registerAtOnce(service, sameManifest);

        assertThat(accepted.get()).as("registrations accepted").isEqualTo(1);
        assertThat(duplicates.get()).as("requests rejected as duplicates").isEqualTo(19);
        assertThat(shipments.listByCarrier(CARRIER_ID)).as("shipments stored").hasSize(1);
    }

    @Test
    void differentManifestsSentAtOnceAreAllRegistered() throws InterruptedException {        // TC12.2
        ShipmentRegistrationService service = serviceWith(slowButWorkingTariffs());
        List<DispatchManifest> different = new ArrayList<>();
        for (int i = 0; i < 20; i++) { // twenty different manifest numbers
            different.add(manifest("M-" + i, 1));
        }

        registerAtOnce(service, different);

        assertThat(accepted.get()).as("registrations accepted").isEqualTo(20);
        assertThat(shipments.listByCarrier(CARRIER_ID)).as("shipments stored").hasSize(20);
    }

    // ---------- R13: registration time when the tariff service hangs ----------

    @Test
    void tenParcelsFinishWithinFiveSecondsWhenTheTariffServiceHangs() {                       // TC13.2
        // Each lookup waits for the 2 s timeout and then fails, as RestTariffClient would.
        TariffClient hangingTariffs = code -> {
            pause(2000);
            return Optional.empty();
        };
        ShipmentRegistrationService service = serviceWith(hangingTariffs);

        long startTime = System.currentTimeMillis();
        ShipmentRecord record = service.register(manifest("M-SLOW", 10), RAW);
        long elapsedMs = System.currentTimeMillis() - startTime;

        assertThat(elapsedMs).as("registration time in ms").isLessThan(5000);
        assertThat(record.parcels()).hasSize(10)
                .allSatisfy(p -> assertThat(p.rating()).isEqualTo(Rating.UNRATED));
    }

    // helpers

    private ShipmentRegistrationService serviceWith(TariffClient tariffs) {
        return new ShipmentRegistrationService(shipments, new InMemoryManifestArchive(), tariffs,
                new ChargeCalculator(), new ManifestMapper(),
                Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC));
    }

    /** A working tariff service that takes 20 ms per lookup */
    private static TariffClient slowButWorkingTariffs() {
        return code -> {
            pause(20);
            return Optional.of(TRF_1);
        };
    }

    /** A manifest with the given number of parcels, each with a different tariff code. */
    private static DispatchManifest manifest(String manifestNo, int parcelCount) {
        List<ParcelDto> parcels = new ArrayList<>();
        for (int i = 1; i <= parcelCount; i++) {
            parcels.add(new ParcelDto("TRF-" + i, new BigDecimal("1.0")));
        }
        return new DispatchManifest(manifestNo,
                new CarrierDto(CARRIER_ID, "Campus Couriers", "ops@campus-couriers.example"),
                LocalDate.parse("2026-11-20"), "EDI-01", parcels);
    }

    /** Starts every registration at the same moment and waits for them all to finish. */
    private void registerAtOnce(ShipmentRegistrationService service, List<DispatchManifest> manifests)
            throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (DispatchManifest manifest : manifests) {
            Thread thread = new Thread(() -> {
                try {
                    start.await();
                    service.register(manifest, RAW);
                    accepted.incrementAndGet();
                } catch (DuplicateManifestException e) {
                    duplicates.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            thread.start();
            threads.add(thread);
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }


}
