package de.campusshop.dispatch.client;

import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.GET;

class RestTariffClientTest {

    private static final String BASE_URL = "http://tariff.test";

    private MockRestServiceServer server;
    private RestTariffClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        // Must bind BEFORE build(), otherwise the mock server isn't wired in.
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RestTariffClient(builder.build(), new ManifestMapper());
    }

    @Test
    void returnsTariffOn200() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andExpect(method(GET))
                .andRespond(withSuccess("""
                        {"tariffCode":"TRF-1","serviceName":"Standard","baseFee":4.5,
                         "pricePerKg":1.2,"fuelSurchargeRate":0.1,"transitDays":2}
                        """, MediaType.APPLICATION_JSON));

        Optional<Tariff> result = client.findTariff("TRF-1");

        assertThat(result).isPresent();
        Tariff tariff = result.get();
        assertThat(tariff.code()).isEqualTo("TRF-1");
        assertThat(tariff.serviceName()).isEqualTo("Standard");
        assertThat(tariff.baseFee()).isEqualByComparingTo("4.50");
        assertThat(tariff.pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(tariff.fuelSurchargeRate()).isEqualByComparingTo("0.10");
        server.verify();
    }

    @Test
    void returnsEmptyOn404() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-350"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.findTariff("TRF-350")).isEmpty();
        server.verify();
    }

    @Test
    void returnsEmptyOn500() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withServerError());

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

    @Test
    void incompleteTariffIsTreatedAsUnknown() {  // TC5.4: 200 OK but baseFee missing
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withSuccess("""
                        {"tariffCode":"TRF-1","serviceName":"Standard",
                         "pricePerKg":1.2,"fuelSurchargeRate":0.1,"transitDays":2}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

    @Test
    void tariffWithoutPricePerKgIsTreatedAsUnknown() {  // TC5.4b: pricePerKg missing
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withSuccess("""
                        {"tariffCode":"TRF-1","serviceName":"Standard",
                         "baseFee":4.5,"fuelSurchargeRate":0.1,"transitDays":2}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

    @Test
    void tariffWithoutFuelSurchargeIsTreatedAsUnknown() {  // TC5.4c: fuelSurchargeRate missing
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withSuccess("""
                        {"tariffCode":"TRF-1","serviceName":"Standard",
                         "baseFee":4.5,"pricePerKg":1.2,"transitDays":2}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.findTariff("TRF-1")).isEmpty();
        server.verify();
    }

}

