package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import software.amazon.awssdk.services.dynamodb.paginators.QueryIterable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for the DynamoDB mapping with a mocked {@link DynamoDbClient}
 */
@ExtendWith(MockitoExtension.class)
class DynamoShipmentRepositoryTest {

    private static final String TABLE = "campusshop-shipments";

    @Mock
    private DynamoDbClient dynamo;

    private DynamoShipmentRepository repository;

    private static final ShipmentItem ITEM = new ShipmentItem(
            "1f2e3d4c-5b6a-4789-8abc-def012345678",
            "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
            "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
            LocalDate.parse("2026-11-20"),
            Instant.parse("2026-11-20T09:15:00Z"),
            ShipmentState.REGISTERED,
            2,
            new BigDecimal("16.99"),
            "manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/1f2e3d4c-5b6a-4789-8abc-def012345678.json");

    private static Map<String, AttributeValue> storedItem() {
        return Map.of(
                "shipmentRef", AttributeValue.fromS(ITEM.shipmentRef()),
                "manifestNo", AttributeValue.fromS(ITEM.manifestNo()),
                "carrierId", AttributeValue.fromS(ITEM.carrierId()),
                "dispatchDate", AttributeValue.fromS("2026-11-20"),
                "registeredAt", AttributeValue.fromS("2026-11-20T09:15:00Z"),
                "state", AttributeValue.fromS("REGISTERED"),
                "parcelCount", AttributeValue.fromN("2"),
                "totalCharge", AttributeValue.fromN("16.99"),
                "manifestKey", AttributeValue.fromS(ITEM.manifestKey()));
    }

    @BeforeEach
    void setUp() {
        DispatchProperties properties = new DispatchProperties(
                new DispatchProperties.Archive("bucket"),
                new DispatchProperties.Shipments(TABLE),
                new DispatchProperties.Aws("http://localhost:4566", "eu-central-1", "test", "test"));
        repository = new DynamoShipmentRepository(dynamo, properties);
    }

    @Test
    void putWritesEveryAttributeWithTheRightType() {
        repository.put(ITEM);

        ArgumentCaptor<PutItemRequest> request = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo).putItem(request.capture());
        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        assertThat(request.getValue().item()).isEqualTo(storedItem());
    }

    @Test
    void totalChargeIsNeverWrittenInScientificNotation() {
        ShipmentItem large = new ShipmentItem(ITEM.shipmentRef(), ITEM.manifestNo(), ITEM.carrierId(),
                ITEM.dispatchDate(), ITEM.registeredAt(), ITEM.state(), 1, new BigDecimal("1E+3"),
                ITEM.manifestKey());

        repository.put(large);

        ArgumentCaptor<PutItemRequest> request = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo).putItem(request.capture());
        assertThat(request.getValue().item().get("totalCharge").n()).isEqualTo("1000");
    }

    @Test
    void getMapsTheStoredItemBack() {
        when(dynamo.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(storedItem()).build());

        assertThat(repository.get(ITEM.shipmentRef())).contains(ITEM);

        ArgumentCaptor<GetItemRequest> request = ArgumentCaptor.forClass(GetItemRequest.class);
        verify(dynamo).getItem(request.capture());
        assertThat(request.getValue().key())
                .isEqualTo(Map.of("shipmentRef", AttributeValue.fromS(ITEM.shipmentRef())));
    }

    @Test
    void getReturnsEmptyWhenThereIsNoItem() {
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());

        assertThat(repository.get("00000000-0000-4000-8000-000000000000")).isEmpty();
    }

    @Test
    void duplicateCheckQueriesTheManifestIndex() {
        when(dynamo.query(any(QueryRequest.class))).thenReturn(QueryResponse.builder().count(1).build());

        assertThat(repository.manifestExists(ITEM.manifestNo())).isTrue();

        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamo).query(request.capture());
        assertThat(request.getValue().indexName()).isEqualTo("manifest-index");
        assertThat(request.getValue().expressionAttributeValues().get(":m").s()).isEqualTo(ITEM.manifestNo());
        verify(dynamo, never()).scan(any(ScanRequest.class));
    }

    @Test
    void unknownManifestIsNotADuplicate() {
        when(dynamo.query(any(QueryRequest.class))).thenReturn(QueryResponse.builder().count(0).build());

        assertThat(repository.manifestExists("6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a")).isFalse();
    }

    @Test
    void listByCarrierQueriesTheCarrierIndexOldestFirstAndFollowsPages() {
        when(dynamo.queryPaginator(any(QueryRequest.class)))
                .thenAnswer(inv -> new QueryIterable(dynamo, inv.getArgument(0)));
        Map<String, AttributeValue> lastKey = Map.of("shipmentRef", AttributeValue.fromS(ITEM.shipmentRef()));
        when(dynamo.query(any(QueryRequest.class)))
                .thenReturn(QueryResponse.builder().items(storedItem()).lastEvaluatedKey(lastKey).build())
                .thenReturn(QueryResponse.builder().items(storedItem()).build());

        List<ShipmentItem> items = repository.listByCarrier(ITEM.carrierId());

        assertThat(items).containsExactly(ITEM, ITEM);   // both pages
        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamo, org.mockito.Mockito.times(2)).query(request.capture());
        QueryRequest first = request.getAllValues().get(0);
        assertThat(first.indexName()).isEqualTo("carrier-dispatch-index");
        assertThat(first.scanIndexForward()).isTrue();
        assertThat(first.expressionAttributeValues().get(":c").s()).isEqualTo(ITEM.carrierId());
        verify(dynamo, never()).scan(any(ScanRequest.class));
    }

    @Test
    void removeDeletesByPartitionKey() {
        repository.remove(ITEM.shipmentRef());

        ArgumentCaptor<DeleteItemRequest> request = ArgumentCaptor.forClass(DeleteItemRequest.class);
        verify(dynamo).deleteItem(request.capture());
        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        assertThat(request.getValue().key())
                .isEqualTo(Map.of("shipmentRef", AttributeValue.fromS(ITEM.shipmentRef())));
    }
}
