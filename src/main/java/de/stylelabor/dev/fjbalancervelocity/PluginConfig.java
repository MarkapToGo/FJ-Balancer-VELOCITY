package de.stylelabor.dev.fjbalancervelocity;

import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Values of config.yml. Missing entries fall back to the bundled default file. */
class PluginConfig {

    private static final String RCON_SERVERS = "performance.servers";

    /** RCON access of one backend server. The host is null if it isn't configured. */
    record Rcon(String host, int port, String password) {
        @Override
        public String toString() {
            return host + ":" + port; // Keeps the password out of logs
        }
    }

    /** Keeps passwords exactly as written. Otherwise YAML would read 0123 without quotes as the number 83. */
    private static class ConfigConstructor extends SafeConstructor {

        ConfigConstructor() {
            super(new LoaderOptions());
        }

        @Override
        protected void constructMapping2ndStep(MappingNode node, Map<Object, Object> mapping) {
            for (NodeTuple entry : node.getValue()) {
                if (entry.getKeyNode() instanceof ScalarNode key && key.getValue().equals("password")
                        && entry.getValueNode() instanceof ScalarNode value && !value.getTag().equals(Tag.NULL)) {
                    value.setTag(Tag.STR);
                }
            }
            super.constructMapping2ndStep(node, mapping);
        }
    }

    private final Map<String, Object> values = new HashMap<>();

    /**
     * Reads the config and creates the default file if there is none.
     *
     * @throws IOException if the file can't be read or contains invalid values
     */
    static PluginConfig load(Path file) throws IOException {
        PluginConfig config = defaults();
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, defaultText());
            }
            Object data = YamlFiles.read(file, new Yaml(new ConfigConstructor()));
            if (data != null) {
                config.addAll("", (Map<?, ?>) data);
            }
            config.halfLifeDays();
            config.welcomeDelaySeconds();
            config.reloadIntervalSeconds();
            config.performanceIntervalSeconds();
            config.rconServers();
        } catch (MarkedYAMLException e) {
            // Message and cause would print parts of the file, which may contain RCON passwords
            throw new IOException("Invalid config: YAML error"
                    + (e.getProblemMark() == null ? "" : " in line " + (e.getProblemMark().getLine() + 1))
                    + ". Check the indentation and put passwords and texts in quotes");
        } catch (RuntimeException e) {
            throw new IOException("Invalid config: " + e.getMessage(), e);
        }
        return config;
    }

    static PluginConfig defaults() {
        PluginConfig config = new PluginConfig();
        config.addAll("", new Yaml().<Map<?, ?>>load(defaultText()));
        return config;
    }

    private static String defaultText() {
        try (InputStream in = PluginConfig.class.getResourceAsStream("/config.yml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Bundled config.yml is not readable", e);
        }
    }

    private void addAll(String prefix, Map<?, ?> section) {
        section.forEach((key, value) -> {
            if (value instanceof Map<?, ?> map && !RCON_SERVERS.equals(prefix + key)) {
                addAll(prefix + key + ".", map);
            } else if (value != null) {
                values.put(prefix + key, value);
            }
        });
    }

    double halfLifeDays() {
        return number("activity-half-life-days").doubleValue();
    }

    long welcomeDelaySeconds() {
        return number("welcome-delay-seconds").longValue();
    }

    long reloadIntervalSeconds() {
        return number("reload-interval-seconds").longValue();
    }

    boolean performanceEnabled() {
        if (values.get("performance.enabled") instanceof Boolean enabled) {
            return enabled;
        }
        throw new IllegalArgumentException("performance.enabled must be true or false");
    }

    long performanceIntervalSeconds() {
        return Math.max(5, number("performance.check-interval-seconds").longValue());
    }

    /** @return RCON access by server name, empty if the performance check is disabled */
    Map<String, Rcon> rconServers() {
        Map<String, Rcon> servers = new LinkedHashMap<>();
        if (!performanceEnabled()) {
            return servers;
        }
        if (!(values.get(RCON_SERVERS) instanceof Map<?, ?> entries)) {
            throw new IllegalArgumentException(RCON_SERVERS + " must be a list of server names with their settings");
        }
        entries.forEach((name, entry) -> {
            String path = RCON_SERVERS + "." + name;
            if (!(entry instanceof Map<?, ?> settings)) {
                throw new IllegalArgumentException(path + " needs a port and a password");
            }
            if (!(settings.get("port") instanceof Integer port) || port < 1 || port > 65535) {
                throw new IllegalArgumentException(path + ".port must be a number from 1 to 65535");
            }
            Object password = settings.get("password");
            if (password == null || password.toString().isEmpty()) {
                throw new IllegalArgumentException(path + ".password is missing");
            }
            Object host = settings.get("host");
            servers.put(name.toString(), new Rcon(host == null ? null : host.toString(), port, password.toString()));
        });
        return servers;
    }

    private Number number(String key) {
        if (values.get(key) instanceof Number number) {
            return number;
        }
        throw new IllegalArgumentException(key + " must be a number");
    }

    /** @param placeholders alternating names and values, e.g. "server", "lobby" */
    Component message(Locale locale, String key, String... placeholders) {
        String language = locale != null && locale.getLanguage().equals("de") ? "de" : "en";
        Component message = LegacyComponentSerializer.legacyAmpersand()
                .deserialize(values.get("messages." + language + "." + key).toString());
        // Inserted after parsing the colors, so player input can't add formatting
        for (int i = 0; i < placeholders.length; i += 2) {
            String name = "{" + placeholders[i] + "}";
            String value = placeholders[i + 1];
            message = message.replaceText(builder -> builder.matchLiteral(name).replacement(value));
        }
        return message;
    }

    void send(Player player, String key, String... placeholders) {
        player.sendMessage(message(player.getEffectiveLocale(), key, placeholders));
    }
}
