package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.OptimizerRegistry;
import com.hospitalscheduler.service.HospitalWeekJsonCodec;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

class ExperimentSettingsTest {
    @Test void tuningOnlyChangesTheChosenSettingAndPreservesTheOthers() {
        var configs = ExperimentLabController.tuningJson("ga.v1", "{\"populationSize\":20,\"mutationProbability\":0.1}", "0.05,0.2,0.05");
        assertEquals(2, configs.size());
        var parsed = HospitalWeekJsonCodec.parseObjectJson(configs.get(1));
        assertEquals(20, ((Number)parsed.get("populationSize")).intValue());
        assertEquals(.2, ((Number)parsed.get("mutationProbability")).doubleValue());
        configs.forEach(json -> assertNotNull(OptimizerRegistry.implemented().create("ga.v1", LocalDate.of(2026,12,14), json)));
    }

    @Test void coolingGridUsesGeometricCoolingEvenIfTheSettingsScreenSelectedLinear() {
        var configs = ExperimentLabController.tuningJson("sa.v1", "{\"cooling\":\"LINEAR\",\"step\":0.1,\"initialTemperature\":100}", "0.90,0.95");
        var parsed = HospitalWeekJsonCodec.parseObjectJson(configs.get(0));
        assertEquals("GEOMETRIC", parsed.get("cooling"));
        assertFalse(parsed.containsKey("step"));
        configs.forEach(json -> assertNotNull(OptimizerRegistry.implemented().create("sa.v1", LocalDate.of(2026,12,14), json)));
    }

    @Test void tuningRejectsInvalidRatesAndFractionalCounts() {
        assertThrows(IllegalArgumentException.class, () -> ExperimentLabController.tuningJson("ga.v1", "{}", "NaN"));
        assertThrows(IllegalArgumentException.class, () -> ExperimentLabController.tuningJson("sa.v1", "{}", "1"));
        assertThrows(IllegalArgumentException.class, () -> ExperimentLabController.tuningJson("tabu.v1", "{}", "2.5"));
        assertThrows(IllegalArgumentException.class, () -> ExperimentLabController.tuningJson("hc.v1", "{}", "-1"));
    }
}
