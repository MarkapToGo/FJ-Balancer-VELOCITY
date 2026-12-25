package de.stylelabor.dev.fjbalancervelocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyReloadEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Plugin(
        id = "fj-balancer-velocity",
        name = "FJ-Balancer-VELOCITY",
        version = BuildConstants.VERSION
)
public class FJ_Balancer_VELOCITY {

    private static final Path DIRECTORY = Path.of("plugins", "Markap-FJ-BALANCER");
    private static final int CHECK_INTERVAL_SECONDS = 10;
    private static final int CHECK_TIMEOUT_SECONDS = 5;
    private static final double SECONDS_PER_DAY = 24 * 60 * 60;
    private static final double SAMPLE_INTERVAL_DAYS = 1.0 / (24 * 60);

    @Inject
    private Logger logger;

    @Inject
    private ProxyServer server;

    /** Whether a server answered the last check. Servers that weren't checked yet are missing. */
    private final Map<String, Boolean> serverStatus = new ConcurrentHashMap<>();
    /** Servers players are being moved to without having chosen it. */
    private final Map<UUID, String> redirects = new ConcurrentHashMap<>();
    private volatile PluginConfig config = PluginConfig.defaults();
    private PlayerDataStore dataStore;
    private ServerBalancer balancer;
    private final List<ScheduledTask> configTasks = new ArrayList<>();
    private final List<PerformanceMonitor> monitors = new ArrayList<>();

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        dataStore = new PlayerDataStore(DIRECTORY, logger);
        dataStore.loadOnStartup();
        balancer = new ServerBalancer(DIRECTORY, logger, Clock.systemUTC());
        balancer.load();
        loadConfig();

        CommandManager commands = server.getCommandManager();
        commands.register(commands.metaBuilder("fjv-reload").plugin(this).build(), new ReloadCommand(this));
        commands.register(commands.metaBuilder("stylelabor-server").aliases("switch-server").plugin(this).build(),
                new StylelaborServerCommand(this, server, logger));

        server.getScheduler().buildTask(this, this::checkServers)
                .repeat(CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS).schedule();
        server.getScheduler().buildTask(this,
                        () -> balancer.sample(playerCounts(), SAMPLE_INTERVAL_DAYS, config.halfLifeDays()))
                .delay(1, TimeUnit.MINUTES).repeat(1, TimeUnit.MINUTES).schedule();

        logger.info("\n################################\n##                            ##\n##   FJ Balancer [Velocity]   ##\n##      coded by Markap       ##\n##                            ##\n################################");
    }

    PluginConfig getConfig() {
        return config;
    }

    /** Reloads config and player data. Whatever can't be read keeps its current values. */
    boolean reload() {
        boolean configOk = loadConfig();
        boolean dataOk = dataStore.reload();
        return configOk && dataOk;
    }

    private synchronized boolean loadConfig() {
        boolean success = true;
        try {
            config = PluginConfig.load(DIRECTORY.resolve("config.yml"));
        } catch (IOException e) {
            logger.error("Failed to load config.yml, keeping the current settings", e);
            success = false;
        }

        stopConfigTasks();
        long interval = config.reloadIntervalSeconds();
        if (interval > 0) {
            // Pick up manual edits of the data files
            configTasks.add(server.getScheduler().buildTask(this, () -> dataStore.reload())
                    .delay(interval, TimeUnit.SECONDS).repeat(interval, TimeUnit.SECONDS).schedule());
        }
        config.rconServers().forEach(this::startMonitor);
        return success;
    }

    private void startMonitor(String name, PluginConfig.Rcon rcon) {
        Optional<RegisteredServer> target = server.getServer(name);
        if (target.isEmpty()) {
            logger.warn("[EXPERIMENTAL] Server {} from the performance settings doesn't exist in velocity.toml", name);
            return;
        }
        RegisteredServer backend = target.get();
        String realName = backend.getServerInfo().getName();
        String host = rcon.host() != null ? rcon.host() : backend.getServerInfo().getAddress().getHostString();
        PerformanceMonitor monitor = new PerformanceMonitor(realName,
                new PluginConfig.Rcon(host, rcon.port(), rcon.password()), logger);
        monitors.add(monitor);

        long interval = config.performanceIntervalSeconds();
        configTasks.add(server.getScheduler().buildTask(this, () -> monitor.measure().ifPresent(mspt -> {
            // Looked up again, because Velocity replaces the server object if its address changes
            if (server.getServer(realName).filter(s -> !s.getPlayersConnected().isEmpty()).isPresent()) {
                balancer.sampleMspt(realName, mspt, interval / SECONDS_PER_DAY, config.halfLifeDays());
            }
        })).repeat(interval, TimeUnit.SECONDS).schedule());
    }

    private void stopConfigTasks() {
        configTasks.forEach(ScheduledTask::cancel);
        configTasks.clear();
        monitors.forEach(PerformanceMonitor::close);
        monitors.clear();
    }

    /** After "/velocity reload" servers may be new or have another address. */
    @Subscribe
    public void onProxyReload(ProxyReloadEvent event) {
        loadConfig();
    }

    @Subscribe
    public synchronized void onProxyShutdown(ProxyShutdownEvent event) {
        stopConfigTasks();
    }

    @Subscribe
    public void onPlayerJoin(PostLoginEvent event) {
        long delay = config.welcomeDelaySeconds();
        if (delay < 0) {
            return;
        }
        Player player = event.getPlayer();
        // The client only sends its language after joining, so the locale is read when the message is sent
        server.getScheduler().buildTask(this, () -> {
            if (player.isActive()) {
                config.send(player, "welcome", "player", player.getUsername());
            }
        }).delay(delay, TimeUnit.SECONDS).schedule();
    }

    /**
     * Sends new players to the server with the lowest load and returning players to their last server.
     * If the chosen server can't be reached, Velocity falls back to its own "try" list.
     */
    @Subscribe
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        if (dataStore.markJoined(uuid)) {
            Map<String, Integer> counts = playerCounts();
            if (counts.isEmpty()) {
                logger.warn("No server is known to be online, choosing from all servers for {}", player.getUsername());
                counts = playerCounts(true);
            }
            Map<String, Integer> candidates = counts;
            balancer.assign(uuid, candidates, config.halfLifeDays(), config.performanceEnabled()).flatMap(server::getServer).ifPresent(target -> {
                String name = target.getServerInfo().getName();
                event.setInitialServer(target);
                logger.info("New player {} sent to server {} ({} online, {} on average{})", player.getUsername(), name,
                        candidates.get(name), String.format(Locale.ROOT, "%.1f", balancer.averagePlayers(name)),
                        config.performanceEnabled() && balancer.averageMspt(name) > 0 ? String.format(Locale.ROOT, ", %.1f ms per tick", balancer.averageMspt(name)) : "");
            });
            forgetIfGone(player);
            return;
        }

        dataStore.getLastServer(uuid).flatMap(server::getServer).ifPresent(target -> {
            String name = target.getServerInfo().getName();
            event.setInitialServer(target);
            balancer.connecting(uuid, name);
            logger.info("Player {} sent to last server {}", player.getUsername(), name);
        });
        forgetIfGone(player);
    }

    /** If the player already left, no other event would remove the "connecting" entry anymore. */
    private void forgetIfGone(Player player) {
        if (!player.isActive()) {
            balancer.connected(player.getUniqueId());
        }
    }

    /** Also called if a player can't join a server that is offline. Runs last to see the final result. */
    @Subscribe(order = PostOrder.LAST)
    public void onKickedFromServer(KickedFromServerEvent event) {
        if (event.getResult() instanceof KickedFromServerEvent.RedirectPlayer redirect) {
            redirects.put(event.getPlayer().getUniqueId(), redirect.getServer().getServerInfo().getName());
        }
    }

    /**
     * Every server a player switches to becomes the last server. Being moved because a server went offline
     * doesn't count, otherwise players would stay on the replacement server after every restart.
     */
    @Subscribe
    public void onServerConnected(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        balancer.connected(uuid);
        String redirect = redirects.remove(uuid);
        player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).ifPresent(name -> {
            if (!name.equals(redirect) || dataStore.getLastServer(uuid).isEmpty()) {
                dataStore.setLastServer(uuid, name);
            }
        });
    }

    @Subscribe
    public void onPlayerDisconnect(DisconnectEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        balancer.connected(uuid);
        redirects.remove(uuid);
    }

    /** Remembers which servers answer, so joining players don't have to wait for a check. */
    private void checkServers() {
        for (RegisteredServer candidate : server.getAllServers()) {
            String name = candidate.getServerInfo().getName();
            candidate.ping().orTimeout(CHECK_TIMEOUT_SECONDS, TimeUnit.SECONDS).whenComplete((ping, error) -> {
                Boolean before = serverStatus.put(name, error == null);
                if (error != null && !Boolean.FALSE.equals(before)) {
                    logger.warn("Server {} doesn't answer pings, new players are sent to other servers. "
                            + "If it is running, check that enable-status=true is set in its server.properties", name);
                } else if (error == null && Boolean.FALSE.equals(before)) {
                    logger.info("Server {} answers again", name);
                }
            });
        }
    }

    /** Player count of every server that is online. */
    private Map<String, Integer> playerCounts() {
        return playerCounts(false);
    }

    private Map<String, Integer> playerCounts(boolean includeOffline) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RegisteredServer candidate : server.getAllServers()) {
            String name = candidate.getServerInfo().getName();
            if (includeOffline || Boolean.TRUE.equals(serverStatus.get(name))) {
                counts.put(name, candidate.getPlayersConnected().size());
            }
        }
        return counts;
    }
}
