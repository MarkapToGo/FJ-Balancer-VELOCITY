package de.stylelabor.dev.fjbalancervelocity;

import org.slf4j.Logger;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;

/**
 * Decides where new players go. The load of a server is the number of players online or currently
 * connecting, plus its average player count of the last days (recent days count more).
 * Experimental: servers with a high tick time (MSPT) get an extra penalty.
 */
class ServerBalancer {

    static final double SLOW_MSPT = 40;
    static final double OVERLOADED_MSPT = 50;
    /** Just below {@link #OVERLOADED_MSPT} a server counts as if it had this many more players. */
    private static final double SLOW_PENALTY = 5;
    /** Overloaded servers are only used if all servers are overloaded. */
    private static final double OVERLOADED_PENALTY = 100_000;
    private static final double MIN_MSPT_DAYS = 5.0 / (24 * 60);
    /** Without this limit an overloaded server that nobody plays on would be avoided forever. */
    private static final long MAX_MSPT_AGE = Duration.ofDays(1).toMillis();

    private final Clock clock;
    private final DecayingAverages players;
    private final DecayingAverages mspt;
    private final Map<UUID, String> connecting = new HashMap<>();

    ServerBalancer(Path directory, Logger logger, Clock clock) {
        this.clock = clock;
        this.players = new DecayingAverages(directory.resolve("activity.yml"), logger);
        this.mspt = new DecayingAverages(directory.resolve("performance.yml"), logger);
    }

    synchronized void load() {
        players.load(clock.millis());
        mspt.load(clock.millis());
    }

    /** Adds the current player counts to the averages. Offline servers must be left out. */
    synchronized void sample(Map<String, Integer> online, double elapsedDays, double halfLifeDays) {
        if (halfLifeDays > 0) {
            online.forEach((name, count) -> players.add(name, count, elapsedDays, halfLifeDays, clock.millis()));
            players.save();
        }
    }

    /** Adds a measured tick time. Empty servers are always fast, so only measure while players are online. */
    synchronized void sampleMspt(String name, double value, double elapsedDays, double halfLifeDays) {
        // Start again after a long break, otherwise one new value would bring the outdated average back
        mspt.removeOlderThan(name, MAX_MSPT_AGE, clock.millis());
        mspt.add(name, value, elapsedDays, halfLifeDays, clock.millis());
        mspt.save();
    }

    /** Picks the server with the lowest load and counts the player there until {@link #connected}. */
    synchronized Optional<String> assign(UUID player, Map<String, Integer> online, double halfLifeDays, boolean useMspt) {
        Optional<String> target = online.keySet().stream()
                .min(Comparator.comparingDouble(name -> load(name, online.get(name), halfLifeDays, useMspt)));
        target.ifPresent(name -> connecting.put(player, name));
        return target;
    }

    synchronized void connecting(UUID player, String serverName) {
        connecting.put(player, serverName);
    }

    /** The player arrived on a server or left the proxy. */
    synchronized void connected(UUID player) {
        connecting.remove(player);
    }

    synchronized double averagePlayers(String name) {
        return players.get(name);
    }

    synchronized double averageMspt(String name) {
        return mspt.get(name);
    }

    private double load(String name, int online, double halfLifeDays, boolean useMspt) {
        long arriving = connecting.values().stream().filter(name::equals).count();
        double load = online + arriving;
        if (halfLifeDays > 0) {
            load += players.get(name);
        }
        if (useMspt && mspt.isReliable(name, MIN_MSPT_DAYS, halfLifeDays, MAX_MSPT_AGE, clock.millis())) {
            load += penalty(mspt.get(name));
        }
        return load;
    }

    static double penalty(double mspt) {
        if (mspt >= OVERLOADED_MSPT) {
            return OVERLOADED_PENALTY;
        }
        return Math.max(0, (mspt - SLOW_MSPT) / (OVERLOADED_MSPT - SLOW_MSPT) * SLOW_PENALTY);
    }
}
