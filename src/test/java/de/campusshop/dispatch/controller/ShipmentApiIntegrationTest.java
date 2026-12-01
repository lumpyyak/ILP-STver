package de.campusshop.dispatch.controller;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;

import java.util.List;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Drives the whole API in-process with the {@code inmemory} profile (in-memory S3 and DynamoDB
 * replacements) and simulated tariffs, so no Docker is needed.
 */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
@AutoConfigureMockMvc
class ShipmentApiIntegrationTest {

    @Autowired
    private MockMvc mvc;

    private static final String CARRIER = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

    private static final String GOOD_CARRIER =
            "{ \"carrierId\": \"" + CARRIER + "\", \"name\": \"Campus Couriers\", \"contactEmail\": \"ops@campus-couriers.example\" }";
    private static final String TWO_PARCELS =
            "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 2.5 }, { \"tariffCode\": \"TRF-2\", \"weightKg\": 0.8 } ]";

    /** A manifest with a fresh manifestNo each time: the in-memory store is shared across tests. */
    private static String manifestJson(String manifestNo, String carrierBlock, String parcels) {
        return """
                { "manifestNo": "%s", "carrier": %s, "dispatchDate": "2026-11-20",
                  "parcels": %s, "carrierInternalNotes": "must be preserved" }
                """.formatted(manifestNo, carrierBlock, parcels);
    }


    private org.springframework.test.web.servlet.ResultActions postManifest(String json) throws Exception {
        return mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }




    @Test
    void registerReadListAndDelete() throws Exception {
        String body = postManifest(manifestJson(java.util.UUID.randomUUID().toString(), GOOD_CARRIER, TWO_PARCELS))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.state").value("REGISTERED"))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.totalCharge").value(16.99))
                .andExpect(jsonPath("$.parcels[0].rating").value("RATED"))
                .andReturn().getResponse().getContentAsString();
        String ref = JsonPath.read(body, "$.shipmentRef");

        mvc.perform(get("/shipments/{ref}", ref))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipmentRef").value(ref));
        mvc.perform(get("/shipments/{ref}/manifest", ref))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.carrierInternalNotes").value("must be preserved"));
        mvc.perform(get("/carriers/{id}/shipments", CARRIER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].shipmentRef", hasItem(ref)));

        mvc.perform(delete("/shipments/{ref}", ref)).andExpect(status().isNoContent());
        mvc.perform(get("/shipments/{ref}", ref))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        mvc.perform(get("/shipments/{ref}/manifest", ref)).andExpect(status().isNotFound());
    }

    @Test
    void invalidManifestsAreRejected() throws Exception {
        String noCarrierId = "{ \"name\": \"Campus Couriers\", \"contactEmail\": \"ops@campus-couriers.example\" }";
        String badEmail = "{ \"carrierId\": \"" + CARRIER + "\", \"contactEmail\": \"not-an-email\" }";
        String uuid = java.util.UUID.randomUUID().toString();

        for (String json : List.of(
                manifestJson(uuid, noCarrierId, TWO_PARCELS),
                manifestJson(uuid, badEmail, TWO_PARCELS),
                manifestJson(uuid, GOOD_CARRIER, "[]"),
                manifestJson(uuid, GOOD_CARRIER, "[ { \"tariffCode\": \"TRF-1\", \"weightKg\": 0 } ]"))) {
            postManifest(json)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        }
        postManifest("{ \"manifestNo\": ")                         // truncated JSON
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_MANIFEST"));
    }

    @Test
    void duplicateManifestIsAConflict() throws Exception {
        String json = manifestJson(java.util.UUID.randomUUID().toString(), GOOD_CARRIER, TWO_PARCELS);
        postManifest(json).andExpect(status().isCreated());
        postManifest(json)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"));
    }

    @Test
    void requestsSpringRejectsStillGetAProblemReport() throws Exception {   // TC-REG.6, R11
        // wrong HTTP method: the endpoint only accepts POST -> 405
        mvc.perform(put("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("REQUEST_REJECTED"))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"))
                .andExpect(jsonPath("$.trace").doesNotExist());          // no stack trace leaked

        // wrong content type: the endpoint only accepts JSON -> 415
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("REQUEST_REJECTED"));

        // unknown path -> 404
        mvc.perform(get("/no-such-endpoint"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("REQUEST_REJECTED"))
                .andExpect(jsonPath("$.path").value("/no-such-endpoint"));
    }

    @Test
    void wrongTypeFieldIsAValidationFailure() throws Exception {            // TC2.4 at API level
        String json = """
                { "manifestNo": "%s", "carrier": %s, "dispatchDate": "20-11-2026", "parcels": %s }
                """.formatted(java.util.UUID.randomUUID().toString(), GOOD_CARRIER, TWO_PARCELS);

        postManifest(json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
    }

}
