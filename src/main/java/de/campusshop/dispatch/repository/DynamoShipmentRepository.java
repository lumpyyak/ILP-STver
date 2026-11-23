package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.List;
import java.util.Optional;

import de.campusshop.dispatch.model.ShipmentState;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * DynamoDB implementation of {@link ShipmentRepository}. The table and both GSIs are pre-created by
 * the environment; never create them here. Use {@code GetItem} and {@code Query} only — no
 * {@code Scan}.
 *
 * <ul>
 *   <li>partition key {@code shipmentRef};</li>
 *   <li>{@code manifest-index}: partition key {@code manifestNo} (duplicate check);</li>
 *   <li>{@code carrier-dispatch-index}: partition key {@code carrierId}, sort key {@code dispatchDate}.</li>
 * </ul>
 *
 * <p>
 */
@Repository
@Profile("!inmemory")
public class DynamoShipmentRepository implements ShipmentRepository {

    static final String MANIFEST_INDEX = "manifest-index";
    static final String CARRIER_DISPATCH_INDEX = "carrier-dispatch-index";

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoShipmentRepository(DynamoDbClient dynamo, DispatchProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.shipments().table();
    }

    @Override
    public void put(ShipmentItem item) {
        Map<String, AttributeValue> attrs = new HashMap<>();
        attrs.put("shipmentRef", s(item.shipmentRef()));
        attrs.put("manifestNo", s(item.manifestNo()));
        attrs.put("carrierId", s(item.carrierId()));
        attrs.put("dispatchDate", s(item.dispatchDate().toString()));   // YYYY-MM-DD
        attrs.put("registeredAt", s(item.registeredAt().toString()));   // ISO-8601
        attrs.put("state", s(item.state().name()));
        attrs.put("parcelCount", n(Integer.toString(item.parcelCount())));
        attrs.put("totalCharge", n(item.totalCharge().toPlainString()));
        attrs.put("manifestKey", s(item.manifestKey()));

        dynamo.putItem(PutItemRequest.builder()
                .tableName(table)
                .item(attrs)
                .build());
    }

    @Override
    public Optional<ShipmentItem> get(String shipmentRef) {
        GetItemResponse response = dynamo.getItem(GetItemRequest.builder()
                .tableName(table)
                .key(Map.of("shipmentRef", s(shipmentRef)))
                .build());
        return response.hasItem() && !response.item().isEmpty()
                ? Optional.of(toShipment(response.item()))
                : Optional.empty();
    }

    @Override
    public boolean manifestExists(String manifestNo) {
        return dynamo.query(QueryRequest.builder()
                        .tableName(table)
                        .indexName(MANIFEST_INDEX)
                        .keyConditionExpression("manifestNo = :m")
                        .expressionAttributeValues(Map.of(":m", s(manifestNo)))
                        .limit(1)
                        .build())
                .count() > 0;
    }

    @Override
    public List<ShipmentItem> listByCarrier(String carrierId) {
        QueryRequest request = QueryRequest.builder()
                .tableName(table)
                .indexName(CARRIER_DISPATCH_INDEX)
                .keyConditionExpression("carrierId = :c")
                .expressionAttributeValues(Map.of(":c", s(carrierId)))
                .scanIndexForward(true)          // oldest dispatchDate first
                .build();

        return dynamo.queryPaginator(request)   // follows LastEvaluatedKey for you
                .items()
                .stream()
                .map(this::toShipment)
                .toList();
    }

    @Override
    public void remove(String shipmentRef) {
        dynamo.deleteItem(DeleteItemRequest.builder()
                .tableName(table)
                .key(Map.of("shipmentRef", s(shipmentRef)))
                .build());
    }

    private ShipmentItem toShipment(Map<String, AttributeValue> item) {
        return new ShipmentItem(
                item.get("shipmentRef").s(),
                item.get("manifestNo").s(),
                item.get("carrierId").s(),
                LocalDate.parse(item.get("dispatchDate").s()),
                Instant.parse(item.get("registeredAt").s()),
                ShipmentState.valueOf(item.get("state").s()),
                Integer.parseInt(item.get("parcelCount").n()),
                new BigDecimal(item.get("totalCharge").n()),
                item.get("manifestKey").s());
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue n(String value) {
        return AttributeValue.builder().n(value).build();
    }

}
