package de.stylelabor.dev.fjbalancervelocity;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

public class StylelaborServerCommand implements SimpleCommand {

    private final FJ_Balancer_VELOCITY plugin;
    private final ProxyServer server;
    private final Logger logger;

    StylelaborServerCommand(FJ_Balancer_VELOCITY plugin, ProxyServer server, Logger logger) {
        this.plugin = plugin;
        this.server = server;
        this.logger = logger;
    }

    @Override
    public void execute(Invocation invocation) {
        if (!(invocation.source() instanceof Player player)) {
            invocation.source().sendMessage(Component.text("This command can only be run by a player."));
            return;
        }

        if (invocation.arguments().length != 1) {
            plugin.getConfig().send(player, "usage", "command", invocation.alias());
            return;
        }

        String input = invocation.arguments()[0];
        Optional<RegisteredServer> target = server.getServer(input);
        if (target.isEmpty()) {
            plugin.getConfig().send(player, "not-found", "server", input);
            return;
        }

        // Server lookup ignores upper/lower case, so continue with the real name
        String serverName = target.get().getServerInfo().getName();
        if (player.getCurrentServer().filter(c -> c.getServerInfo().getName().equals(serverName)).isPresent()) {
            plugin.getConfig().send(player, "already-connected", "server", serverName);
            return;
        }

        logger.info("Player {} is switching to server {}", player.getUsername(), serverName);
        player.createConnectionRequest(target.get()).connectWithIndication().whenComplete((success, error) -> {
            if (error != null) {
                logger.error("Failed to transfer player {} to server {}", player.getUsername(), serverName, error);
            }
            boolean ok = error == null && success;
            plugin.getConfig().send(player, ok ? "success" : "failed", "server", serverName);
        });
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] arguments = invocation.arguments();
        if (arguments.length > 1) {
            return List.of();
        }
        String input = arguments.length == 0 ? "" : arguments[0].toLowerCase(Locale.ROOT);
        return server.getAllServers().stream()
                .map(s -> s.getServerInfo().getName())
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                .sorted()
                .toList();
    }
}
