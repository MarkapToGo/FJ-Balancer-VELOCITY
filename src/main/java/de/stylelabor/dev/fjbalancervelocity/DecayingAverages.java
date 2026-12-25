package de.stylelabor.dev.fjbalancervelocity;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** One average per server in which old values count less and less. Not thread-safe. */
class DecayingAverages {

    /** Weighted sum of the values, sum of the weights and time of the last value in milliseconds. */
    private record Average(double sum, double weight, long updated) {
    }

    private final Path file;
    private final Logger logger;
    private final Map<String, Average> averages = new TreeMap<>();

    DecayingAverages(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    void load(long now) {
        try {
            Object data = YamlFiles.read(file);
            if (data != null) {
                Map<String, Average> loaded = new TreeMap<>();
                ((Map<?, ?>) data).forEach((name, entry) -> {
                    Map<?, ?> values = (Map<?, ?>) entry;
                    long updated = values.get("updated") instanceof Number number ? number.longValue() : now;
                    loaded.put(name.toString(), new Average(((Number) values.get("sum")).doubleValue(),
                            ((Number) values.get("weight")).doubleValue(), updated));
                });
                averages.putAll(loaded);
            }
        } catch (IOException | RuntimeException e) {
            // Only statistics, they build up again on their own
            logger.error("Failed to load {}, starting with empty statistics", file, e);
        }
    }

    void save() {
        Map<String, Map<String, Object>> data = new LinkedHashMap<>();
        averages.forEach((name, a) -> {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("sum", a.sum());
            values.put("weight", a.weight());
            values.put("updated", a.updated());
            data.put(name, values);
        });
        try {
            YamlFiles.write(file, data);
        } catch (IOException e) {
            logger.error("Failed to save {}", file, e);
        }
    }

    /** Without a half-life only the newest value counts. */
    void add(String name, double value, double elapsedDays, double halfLifeDays, long now) {
        double added = weightOf(elapsedDays, halfLifeDays);
        double keep = 1 - added;
        averages.merge(name, new Average(value * added, added, now),
                (old, ignored) -> new Average(old.sum() * keep + value * added, old.weight() * keep + added, now));
    }

    void removeOlderThan(String name, long maxAgeMillis, long now) {
        averages.computeIfPresent(name, (key, average) -> now - average.updated() > maxAgeMillis ? null : average);
    }

    /** @return the average, or 0 if there are no values */
    double get(String name) {
        Average average = averages.get(name);
        return average == null || average.weight() == 0 ? 0 : average.sum() / average.weight();
    }

    /** Whether there are values for at least the given time and the newest one isn't too old. */
    boolean isReliable(String name, double minDays, double halfLifeDays, long maxAgeMillis, long now) {
        Average average = averages.get(name);
        return average != null
                && average.weight() >= weightOf(minDays, halfLifeDays) * 0.999
                && now - average.updated() <= maxAgeMillis;
    }

    private static double weightOf(double days, double halfLifeDays) {
        return halfLifeDays <= 0 ? 1 : 1 - Math.pow(0.5, days / halfLifeDays);
    }
}
