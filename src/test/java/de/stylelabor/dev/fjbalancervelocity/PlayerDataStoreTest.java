package de.stylelabor.dev.fjbalancervelocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerDataStoreTest {

    private static final UUID PLAYER = UUID.fromString("a31f435f-5667-342f-9052-8c3519e5c87a");

    @TempDir
    Path dir;

    private PlayerDataStore open() {
        PlayerDataStore store = new PlayerDataStore(dir, NOPLogger.NOP_LOGGER);
        store.loadOnStartup();
        return store;
    }

    @Test
    void dataSurvivesRestart() {
        PlayerDataStore store = open();
        assertTrue(store.markJoined(PLAYER));
        assertFalse(store.markJoined(PLAYER));
        store.setLastServer(PLAYER, "beta");

        PlayerDataStore restarted = open();
        assertFalse(restarted.markJoined(PLAYER));
        assertEquals(Optional.of("beta"), restarted.getLastServer(PLAYER));
    }

    @Test
    void readsFilesOfOldVersions() throws Exception {
        Files.writeString(dir.resolve("joinedPlayers.yml"), "!!set {!!java.util.UUID '" + PLAYER + "': null}\n");
        Files.writeString(dir.resolve("last-server-data.yml"), "{!!java.util.UUID '" + PLAYER + "': beta}\n");
        PlayerDataStore store = open();
        assertFalse(store.markJoined(PLAYER));
        assertEquals(Optional.of("beta"), store.getLastServer(PLAYER));
    }

    @Test
    void brokenFileIsBackedUpOnStartup() throws Exception {
        Files.writeString(dir.resolve("joinedPlayers.yml"), "a: [broken");
        assertTrue(open().markJoined(PLAYER));
        try (var files = Files.list(dir)) {
            assertTrue(files.anyMatch(f -> f.getFileName().toString().startsWith("joinedPlayers.yml.broken-")));
        }
    }

    @Test
    void failedReloadKeepsData() throws Exception {
        PlayerDataStore store = open();
        store.setLastServer(PLAYER, "beta");
        Files.writeString(dir.resolve("last-server-data.yml"), "[bad");
        assertFalse(store.reload());
        assertEquals(Optional.of("beta"), store.getLastServer(PLAYER));
    }

    @Test
    void emptyFileClearsDataButMissingFileKeepsIt() throws Exception {
        PlayerDataStore store = open();
        store.markJoined(PLAYER);
        store.setLastServer(PLAYER, "beta");
        Files.delete(dir.resolve("joinedPlayers.yml"));
        Files.writeString(dir.resolve("last-server-data.yml"), "");
        assertTrue(store.reload());
        assertFalse(store.markJoined(PLAYER));
        assertTrue(store.getLastServer(PLAYER).isEmpty());

        Files.writeString(dir.resolve("joinedPlayers.yml"), "");
        assertTrue(store.reload());
        assertTrue(store.markJoined(PLAYER));
    }

    @Test
    void invalidEntriesAreSkipped() throws Exception {
        Files.writeString(dir.resolve("joinedPlayers.yml"), "- nonsense\n- " + PLAYER + "\n- 5\n");
        Files.writeString(dir.resolve("last-server-data.yml"), "nonsense: a\n" + PLAYER + ": beta\n");
        PlayerDataStore store = open();
        assertFalse(store.markJoined(PLAYER));
        assertEquals(Optional.of("beta"), store.getLastServer(PLAYER));
    }
}
