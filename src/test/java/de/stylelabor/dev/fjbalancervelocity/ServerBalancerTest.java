package de.stylelabor.dev.fjbalancervelocity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ServerBalancerTest {

    @TempDir
    Path dir;
    ServerBalancer balancer;
    long now = 1_000_000_000_000L;
    final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    };

    @BeforeEach
    void setUp() {
        balancer = new ServerBalancer(dir, NOPLogger.NOP_LOGGER, clock);
    }

    private String assign(Map<String, Integer> online) {
        return balancer.assign(UUID.randomUUID(), online, 3, false).orElseThrow();
    }

    @Test
    void picksServerWithFewestPlayers() {
        assertEquals("b", assign(Map.of("a", 3, "b", 1, "c", 2)));
    }

    @Test
    void nothingToAssignWithoutOnlineServers() {
        assertTrue(balancer.assign(UUID.randomUUID(), Map.of(), 3, false).isEmpty());
    }

    @Test
    void simultaneousJoinsAreSpreadEvenly() {
        Map<String, Integer> result = new HashMap<>();
        for (int i = 0; i < 9; i++) {
            result.merge(assign(Map.of("a", 0, "b", 0, "c", 0)), 1, Integer::sum);
        }
        assertEquals(Map.of("a", 3, "b", 3, "c", 3), result);
    }

    @Test
    void arrivedPlayersAreNoLongerCountedAsConnecting() {
        UUID player = UUID.randomUUID();
        balancer.connecting(player, "a");
        assertEquals("b", assign(Map.of("a", 0, "b", 0)));
        balancer.connected(player);
        assertEquals("a", assign(Map.of("a", 0, "b", 0)));
    }

    @Test
    void busyServerIsAvoidedEvenWhenEmptyRightNow() {
        for (int i = 0; i < 100; i++) {
            balancer.sample(Map.of("a", 10, "b", 2), 0.01, 3);
        }
        assertEquals(10, balancer.averagePlayers("a"), 1e-6);
        assertEquals("b", assign(Map.of("a", 0, "b", 3)));
        assertEquals("a", balancer.assign(UUID.randomUUID(), Map.of("a", 0, "b", 3), 0, false).orElseThrow());
    }

    @Test
    void oldActivityFades() {
        balancer.sample(Map.of("a", 8), 100, 3);
        balancer.sample(Map.of("a", 0), 3, 3); // one half-life later
        assertEquals(4, balancer.averagePlayers("a"), 1e-6);
    }

    @Test
    void offlineServerKeepsItsAverage() {
        balancer.sample(Map.of("a", 8, "b", 1), 1, 3);
        balancer.sample(Map.of("b", 1), 1, 3);
        assertEquals(8, balancer.averagePlayers("a"), 1e-6);
    }

    @Test
    void activitySurvivesRestart() {
        balancer.sample(Map.of("a", 8), 1, 3);
        ServerBalancer restarted = new ServerBalancer(dir, NOPLogger.NOP_LOGGER, clock);
        restarted.load();
        assertEquals(8, restarted.averagePlayers("a"), 1e-6);
    }

    @Test
    void brokenFileIsIgnored() throws Exception {
        Files.writeString(dir.resolve("activity.yml"), "a: 5");
        balancer.load();
        assertEquals(0, balancer.averagePlayers("a"));
    }

    private String assignWithMspt(Map<String, Integer> online) {
        return balancer.assign(UUID.randomUUID(), online, 3, true).orElseThrow();
    }

    @Test
    void penaltyGrowsWithTickTime() {
        assertEquals(0, ServerBalancer.penalty(10));
        assertEquals(0, ServerBalancer.penalty(40));
        assertEquals(2.5, ServerBalancer.penalty(45), 1e-9);
        assertTrue(ServerBalancer.penalty(50) > 1000);
    }

    @Test
    void overloadedServerIsAvoidedOnlyWhenEnabled() {
        balancer.sampleMspt("a", 60, 1, 3);
        assertEquals("b", assignWithMspt(Map.of("a", 0, "b", 50)));
        assertEquals("a", assign(Map.of("a", 0, "b", 50)));
    }

    @Test
    void leastBusyServerIsUsedIfAllAreOverloaded() {
        balancer.sampleMspt("a", 60, 1, 3);
        balancer.sampleMspt("b", 90, 1, 3);
        assertEquals("b", assignWithMspt(Map.of("a", 9, "b", 1)));
    }

    @Test
    void shortLagSpikeIsIgnored() {
        double halfMinute = 0.5 / (24 * 60);
        balancer.sampleMspt("a", 500, halfMinute, 3);
        assertEquals("a", assignWithMspt(Map.of("a", 0, "b", 1)));
        for (int i = 0; i < 9; i++) {
            balancer.sampleMspt("a", 500, halfMinute, 3);
        }
        assertEquals("b", assignWithMspt(Map.of("a", 0, "b", 5)));
    }

    @Test
    void oldTickTimesAreForgottenEvenAfterRestart() {
        balancer.sampleMspt("a", 60, 1, 3);
        balancer = new ServerBalancer(dir, NOPLogger.NOP_LOGGER, clock);
        balancer.load();
        assertEquals("b", assignWithMspt(Map.of("a", 0, "b", 5)));
        now += Duration.ofHours(25).toMillis();
        assertEquals("a", assignWithMspt(Map.of("a", 0, "b", 5)));
    }

    @Test
    void newTickTimeDoesNotBringOutdatedAverageBack() {
        balancer.sampleMspt("a", 60, 1, 3);
        now += Duration.ofHours(25).toMillis();
        balancer.sampleMspt("a", 10, 0.5 / (24 * 60), 3);
        assertEquals(10, balancer.averageMspt("a"), 0.001);
        assertEquals("a", assignWithMspt(Map.of("a", 0, "b", 5)));
    }
}
