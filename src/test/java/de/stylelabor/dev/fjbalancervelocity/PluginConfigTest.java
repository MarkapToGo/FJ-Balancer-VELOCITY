package de.stylelabor.dev.fjbalancervelocity;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class PluginConfigTest {

    @TempDir
    Path dir;

    private static String text(PluginConfig config, Locale locale, String key, String... placeholders) {
        return PlainTextComponentSerializer.plainText().serialize(config.message(locale, key, placeholders));
    }

    @Test
    void createsDefaultFile() throws Exception {
        PluginConfig config = PluginConfig.load(dir.resolve("config.yml"));
        assertTrue(Files.exists(dir.resolve("config.yml")));
        assertEquals(3, config.halfLifeDays());
        assertEquals(5, config.welcomeDelaySeconds());
        assertEquals(60, config.reloadIntervalSeconds());
    }

    @Test
    void missingEntriesUseDefaults() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "welcome-delay-seconds: 1\nmessages:\n  en:\n    success: 'Hi {server}'\n");
        PluginConfig config = PluginConfig.load(dir.resolve("config.yml"));
        assertEquals(1, config.welcomeDelaySeconds());
        assertEquals("Hi beta", text(config, Locale.US, "success", "server", "beta"));
        assertEquals("Erfolgreich zu beta gewechselt!", text(config, Locale.GERMANY, "success", "server", "beta"));
    }

    @Test
    void invalidConfigIsRejected() throws Exception {
        for (String content : new String[]{"[bad", "just text", "welcome-delay-seconds: soon"}) {
            Files.writeString(dir.resolve("config.yml"), content);
            assertThrows(IOException.class, () -> PluginConfig.load(dir.resolve("config.yml")), content);
        }
    }

    @Test
    void playerInputCantAddColors() {
        assertEquals("Server &cnope not found.",
                text(PluginConfig.defaults(), null, "not-found", "server", "&cnope"));
    }

    private PluginConfig load(String content) throws IOException {
        Files.writeString(dir.resolve("config.yml"), content);
        return PluginConfig.load(dir.resolve("config.yml"));
    }

    @Test
    void performanceCheckIsDisabledByDefault() throws Exception {
        assertFalse(PluginConfig.defaults().performanceEnabled());
        assertTrue(load("performance:\n  servers:\n    a: {port: 1, password: x}\n").rconServers().isEmpty());
    }

    @Test
    void readsAnyNumberOfRconServers() throws Exception {
        StringBuilder content = new StringBuilder("performance:\n  enabled: true\n  servers:\n");
        for (int i = 0; i < 30; i++) {
            content.append("    my.server").append(i).append(": {port: ").append(2000 + i).append(", password: 123}\n");
        }
        content.append("    other: {host: 10.0.0.5, port: 1, password: x}\n");
        var servers = load(content.toString()).rconServers();
        assertEquals(31, servers.size());
        assertEquals(new PluginConfig.Rcon(null, 2029, "123"), servers.get("my.server29"));
        assertEquals("10.0.0.5", servers.get("other").host());
    }

    @Test
    void passwordsAreKeptAsWritten() throws Exception {
        for (String password : new String[]{"0123456", "1_000", "yes", "1.50", "2026-12-25", "'0123'"}) {
            var servers = load("performance:\n  enabled: true\n  servers:\n    a: {port: 1, password: " + password + "}\n").rconServers();
            assertEquals(password.replace("'", ""), servers.get("a").password());
        }
        assertThrows(IOException.class, () -> load("performance:\n  enabled: true\n  servers:\n    a:\n      port: 1\n      password:\n"));
    }

    @Test
    void invalidRconSettingsAreRejectedWithoutShowingPasswords() {
        for (String server : new String[]{"5", "{port: 1}", "{port: 99999, password: s3cret}", "{port: x, password: s3cret}",
                "{port: 1, password: s3cret", "{port: 1, password: *s3cret}", "{port: 1, password: !s3cret }"}) {
            IOException e = assertThrows(IOException.class,
                    () -> load("performance:\n  enabled: true\n  servers:\n    a: " + server + "\n"), server);
            assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
        }
    }
}
