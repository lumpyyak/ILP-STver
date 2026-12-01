package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R1: (baseFee + pricePerKg x weightKg) x (1 + fuelSurchargeRate), rounded half-up to 2 dp.
 * Expected values calculated by hand. Equivalence partitions and boundary values (P&Y ch10).
 */
class ChargeCalculatorTest {

    private final ChargeCalculator calculator = new ChargeCalculator();

    @ParameterizedTest(name = "{0}: ({1} + {2} x {4}) x (1 + {3}) = {5}")
    @CsvSource({
            // id,                          baseFee, perKg, surcharge, weightKg, expected
            "TC1.1 typical weight,           4.50,    1.20,  0.10,      2.5,      8.25",
            "TC1.2 just above zero weight,   4.50,    1.20,  0.10,      0.001,    4.95",
            "TC1.3 large weight,             4.50,    1.20,  0.10,      1000,     1324.95",
            "TC1.4 zero surcharge,           4.50,    1.20,  0.00,      1,        5.70",
            "TC1.5 exact half rounds up,     1.00,    0.00,  0.005,     1,        1.01",
            "TC1.6 just below half rounds down, 1.00, 0.00,  0.004,     1,        1.00"
    })
    void chargeFollowsTheFormulaRoundedHalfUp(String id, BigDecimal baseFee, BigDecimal pricePerKg,
                                              BigDecimal surcharge, BigDecimal weightKg, BigDecimal expected) {
        Tariff tariff = new Tariff("TRF-T", "Test", baseFee, pricePerKg, surcharge);

        BigDecimal charge = calculator.charge(tariff, weightKg);

        assertThat(charge).isEqualByComparingTo(expected);
        assertThat(charge.scale()).isEqualTo(2);   // always two decimal places
    }
}