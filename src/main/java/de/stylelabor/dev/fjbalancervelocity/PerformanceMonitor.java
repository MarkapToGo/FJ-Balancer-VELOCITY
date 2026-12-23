package de.stylelabor.dev.fjbalancervelocity;

import org.slf4j.Logger;

import java.io.IOException;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Experimental: reads the average tick time (MSPT) of one backend server over RCON. */
class PerformanceMonitor {

    /** "spark tps" can't be used: spark answers asynchronously, so its RCON answer is always empty. */
    private static final String[] COMMANDS = {"neoforge tps", "tick query"};

    // The decimal separator depends on the language of the server
    private static final Pattern MSPT = Pattern.compile(
            "Overall: [\\d.,]+ TPS \\(([\\d.,]+) ms/tick\\)|Average time per tick: ([\\d.,]+)\\s*ms");

    private final String serverName;
    private final PluginConfig.Rcon rcon;
    private final Logger logger;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean closed;
    private volatile RconClient client;
    private Boolean working;

    PerformanceMonitor(String serverName, PluginConfig.Rcon rcon, Logger logger) {
        this.serverName = serverName;
        this.rcon = rcon;
        this.logger = logger;
    }

    /** Blocks for some seconds if the server doesn't answer. Problems are only logged once. */
    OptionalDouble measure() {
        if (closed || !busy.compareAndSet(false, true)) {
            return OptionalDouble.empty();
        }
        try {
            if (client == null) {
                client = new RconClient(rcon.host(), rcon.port(), rcon.password());
            }
            for (String command : COMMANDS) {
                OptionalDouble mspt = parse(client.command(command));
                if (mspt.isPresent()) {
                    if (!Boolean.TRUE.equals(working)) {
                        logger.info("[EXPERIMENTAL] Reading MSPT of {} with \"{}\"", serverName, command);
                    }
                    working = true;
                    return mspt;
                }
            }
            throw new IOException("neither \"neoforge tps\" nor \"tick query\" returned a tick time");
        } catch (IOException e) {
            disconnect();
            if (!closed && !Boolean.FALSE.equals(working)) {
                logger.warn("[EXPERIMENTAL] Can't read MSPT of {} over RCON: {}", serverName, e.toString());
            }
            working = false;
            return OptionalDouble.empty();
        } finally {
            if (closed) {
                disconnect();
            }
            busy.set(false);
        }
    }

    void close() {
        closed = true;
        disconnect();
    }

    private void disconnect() {
        RconClient current = client;
        client = null;
        if (current != null) {
            current.close();
        }
    }

    static OptionalDouble parse(String answer) {
        Matcher matcher = MSPT.matcher(answer);
        if (!matcher.find()) {
            return OptionalDouble.empty();
        }
        String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        try {
            return OptionalDouble.of(Double.parseDouble(value.replace(',', '.')));
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }
}
