package de.campusshop.dispatch.service;

import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Read and delete operations on registered shipments. Unknown shipments end in
 * {@code ShipmentNotFoundException} (404).
 *
 * <p> Deletion policy: This deletes the archived manifest (code 204 No Content)
 */
@Service
public class ShipmentQueryService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentQueryService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final ManifestMapper mapper;

    public ShipmentQueryService(ShipmentRepository shipments, ManifestArchive archive, ManifestMapper mapper) {
        this.shipments = shipments;
        this.archive = archive;
        this.mapper = mapper;
    }

    public ShipmentSummary find(String shipmentRef) {
        return mapper.toSummary(loadItem(shipmentRef));
    }

    /** Oldest dispatchDate first. */
    public List<ShipmentSummary> listByCarrier(String carrierId) {
        return shipments.listByCarrier(carrierId).stream()
                .map(mapper::toSummary)
                .toList();
    }

    /** The archived manifest bytes. */
    public byte[] manifest(String shipmentRef) {
        ShipmentItem item = loadItem(shipmentRef);
        return archive.fetch(item.manifestKey())
                .orElseThrow(() -> {
                    log.warn("Shipment {} exists but its manifest {} is missing", shipmentRef, item.manifestKey());
                    return new ShipmentNotFoundException(shipmentRef);
                });
    }

    public void delete(String shipmentRef) {
        ShipmentItem item = loadItem(shipmentRef);
        // Remove the archive first: if that fails, the shipment is still indexed and the delete can be retried.
        try {
            archive.remove(item.manifestKey());
        } catch (RuntimeException e) {
            log.warn("Could not remove archived manifest {} for shipment {}; shipment kept so the delete can be retried",
                    item.manifestKey(), shipmentRef, e);
            throw e;
        }
        shipments.remove(shipmentRef);
        log.info("Deleted shipment {} and archived manifest {}", shipmentRef, item.manifestKey());
    }

    /** The stored item, or 404. */
    private ShipmentItem loadItem(String shipmentRef) {
        return shipments.get(shipmentRef).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));
    }
}

