package de.stylelabor.dev.fjbalancervelocity;

import org.junit.jupiter.api.Test;

import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class PerformanceMonitorTest {

    @Test
    void parsesNeoForgeAnswer() {
        // RCON answers contain no line breaks between messages
        assertEquals(OptionalDouble.of(12.345), PerformanceMonitor.parse(
                "Overworld: 20.000 TPS (3.100 ms/tick)Overall: 20.000 TPS (12.345 ms/tick)The Nether: 20.000 TPS (1.000 ms/tick)"));
        assertEquals(OptionalDouble.of(61.5), PerformanceMonitor.parse("Overall: 16,260 TPS (61,500 ms/tick)"));
    }

    @Test
    void parsesTickQueryAnswer() {
        assertEquals(OptionalDouble.of(0.1), PerformanceMonitor.parse(
                "The game is running normallyTarget tick rate: 20,0 per second.\nAverage time per tick: 0,1ms (Target: 50,0ms)Percentiles: P50: 0,0ms"));
    }

    @Test
    void ignoresOtherAnswers() {
        assertTrue(PerformanceMonitor.parse("").isEmpty());
        assertTrue(PerformanceMonitor.parse("Unknown or incomplete command, see below for error").isEmpty());
        assertTrue(PerformanceMonitor.parse("Overall: 20 TPS (1.2.3 ms/tick)").isEmpty());
    }
}
