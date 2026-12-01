package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.RatedParcel;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ManifestKeys;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;

import java.math.BigDecimal;
import java.util.Objects;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers a validated manifest. Dependencies are wired for you through constructor injection.
 *
 * <p>
 * archive in S3, price every parcel, index in DynamoDB, and remove the archived object again if the
 * DynamoDB write fails.
 */
@Service
public class ShipmentRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRegistrationService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final TariffClient tariffClient;
    private final ChargeCalculator calculator;
    private final ManifestMapper mapper;
    private final Clock clock;

    /** One lock per manifest number, so identical manifests are registered one at a time (R12). */
    private final ConcurrentHashMap<String, Object> manifestLocks = new ConcurrentHashMap<>();

    public ShipmentRegistrationService(ShipmentRepository shipments, ManifestArchive archive, TariffClient tariffClient,
                                       ChargeCalculator calculator, ManifestMapper mapper, Clock clock) {
        this.shipments = shipments;
        this.archive = archive;
        this.tariffClient = tariffClient;
        this.calculator = calculator;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * @param manifest    the parsed and validated manifest
     * @param rawManifest the request body exactly as received; this is what goes to S3
     */
    public ShipmentRecord register(DispatchManifest manifest, byte[] rawManifest) {
        Object lock = manifestLocks.computeIfAbsent(manifest.manifestNo(), no -> new Object());
        synchronized (lock) {
            return registerUnlocked(manifest, rawManifest);
        }
    }



    public ShipmentRecord registerUnlocked(DispatchManifest manifest, byte[] rawManifest) {
        String manifestNo = manifest.manifestNo();
        String carrierId = manifest.carrier().carrierId();

        // 1. Duplicate check: before anything is written
        if (shipments.manifestExists(manifestNo)) {
            log.info("Rejected duplicate manifest {} from carrier {}", manifestNo, carrierId);
            throw new DuplicateManifestException(manifestNo);
        }

        // 2. Identity and S3 key
        String shipmentRef = UUID.randomUUID().toString();
        String key = ManifestKeys.keyFor(carrierId, shipmentRef);

        // 3. Archive the exact bytes received (keeps carrierInternalNotes)
        archive.archive(key, rawManifest);

        // 4. Price every parcel, numbered from 1
        List<RatedParcel> parcels = new ArrayList<>();
        List<ParcelDto> inbound = manifest.parcels();
        for (int i = 0; i < inbound.size(); i++) {
            ParcelDto p = inbound.get(i);
            Tariff tariff = tariffClient.findTariff(p.tariffCode()).orElse(null);
            BigDecimal charge = tariff == null ? null : calculator.charge(tariff, p.weightKg());
            parcels.add(new RatedParcel(i + 1, p.tariffCode(), p.weightKg(), tariff, charge));
        }

        // 5. Totals: only RATED charges count; parcelCount counts all of them
        BigDecimal totalCharge = parcels.stream()
                .map(RatedParcel::charge)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int parcelCount = parcels.size();

        // 6. The item that goes into DynamoDB
        ShipmentItem item = new ShipmentItem(
                shipmentRef,
                manifestNo,
                carrierId,
                manifest.dispatchDate(),
                clock.instant(),
                ShipmentState.REGISTERED,
                parcelCount,
                totalCharge,
                key);

        // 7. Index it; if that fails, don't leave an orphaned S3 object behind
        try {
            shipments.put(item);
        } catch (RuntimeException e) {
            log.error("Indexing shipment {} failed; removing archived manifest {}", shipmentRef, key, e);
            try {
                archive.remove(key);
            } catch (RuntimeException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
                log.error("Clean-up of {} also failed", key, cleanupFailure);
            }
            throw e; // the advice maps this to 500 INTERNAL_ERROR
        }

        // 8. Log and respond
        log.info("Registered shipment {} (manifest {}, carrier {}, {} parcels, total {})",
                shipmentRef, manifestNo, carrierId, parcelCount, totalCharge);
        parcels.stream()
                .filter(rp -> rp.tariff() == null)
                .forEach(rp -> log.warn("Shipment {} parcel {} is UNRATED (tariff code {})",
                        shipmentRef, rp.parcelNo(), rp.tariffCode()));

        return mapper.toRecord(item, parcels);
    }
}
