package de.stylelabor.dev.fjbalancervelocity;

import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;

public class ReloadCommand implements SimpleCommand {

    private static final String PERMISSION = "fjbalancer.reload";

    private final FJ_Balancer_VELOCITY plugin;

    ReloadCommand(FJ_Balancer_VELOCITY plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        boolean success = plugin.reload();
        invocation.source().sendMessage(Component.text(success
                ? "FJ-Balancer config and data reloaded."
                : "FJ-Balancer config and data could not be fully reloaded, see the console."));
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }
}
