package de.stylelabor.dev.fjbalancervelocity;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Thread-safe storage of the players who already joined and the last server of each player. */
class PlayerDataStore {

    private final Path joinedPlayersFile;
    private final Path lastServerFile;
    private final Logger logger;

    private Set<UUID> joinedPlayers = new LinkedHashSet<>();
    private Map<UUID, String> lastServers = new LinkedHashMap<>();

    PlayerDataStore(Path directory, Logger logger) {
        this.joinedPlayersFile = directory.resolve("joinedPlayers.yml");
        this.lastServerFile = directory.resolve("last-server-data.yml");
        this.logger = logger;
    }

    synchronized void loadOnStartup() {
        // Keep unreadable files as a backup, otherwise the next save would overwrite them
        if (!reloadJoinedPlayers()) {
            backUp(joinedPlayersFile);
        }
        if (!reloadLastServers()) {
            backUp(lastServerFile);
        }
        logger.info("Loaded {} joined players and {} last servers", joinedPlayers.size(), lastServers.size());
    }

    /** Reloads both files. Data of a missing or unreadable file stays as it is, an empty file clears it. */
    synchronized boolean reload() {
        boolean joinedOk = reloadJoinedPlayers();
        boolean lastOk = reloadLastServers();
        return joinedOk && lastOk;
    }

    /** @return true if the player has never joined before */
    synchronized boolean markJoined(UUID player) {
        if (!joinedPlayers.add(player)) {
            return false;
        }
        save(joinedPlayersFile, joinedPlayers.stream().map(UUID::toString).toList());
        return true;
    }

    synchronized Optional<String> getLastServer(UUID player) {
        return Optional.ofNullable(lastServers.get(player));
    }

    synchronized void setLastServer(UUID player, String serverName) {
        if (serverName.equals(lastServers.put(player, serverName))) {
            return;
        }
        Map<String, String> data = new LinkedHashMap<>();
        lastServers.forEach((uuid, name) -> data.put(uuid.toString(), name));
        save(lastServerFile, data);
    }

    private boolean reloadJoinedPlayers() {
        try {
            Object data = readOrEmpty(joinedPlayersFile);
            if (data != null) {
                // Older versions stored a set, which may be loaded as a map with empty values
                Collection<?> entries = data instanceof Map<?, ?> map ? map.keySet() : (Collection<?>) data;
                Set<UUID> loaded = new LinkedHashSet<>();
                entries.forEach(entry -> parseUuid(entry).ifPresent(loaded::add));
                joinedPlayers = loaded;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            logger.error("Failed to load {}", joinedPlayersFile, e);
            return false;
        }
    }

    private boolean reloadLastServers() {
        try {
            Object data = readOrEmpty(lastServerFile);
            if (data != null) {
                Map<UUID, String> loaded = new LinkedHashMap<>();
                ((Map<?, ?>) data).forEach((uuid, name) -> {
                    if (name != null) {
                        parseUuid(uuid).ifPresent(id -> loaded.put(id, name.toString()));
                    }
                });
                lastServers = loaded;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            logger.error("Failed to load {}", lastServerFile, e);
            return false;
        }
    }

    /** @return the content, an empty map if the file is empty, or null if it is missing */
    private static Object readOrEmpty(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        Object data = YamlFiles.read(file);
        return data == null ? Map.of() : data;
    }

    /** A single wrong entry shouldn't make the whole file unusable. */
    private Optional<UUID> parseUuid(Object value) {
        try {
            return Optional.of(UUID.fromString(String.valueOf(value).trim()));
        } catch (IllegalArgumentException e) {
            logger.warn("Skipping invalid player UUID: {}", value);
            return Optional.empty();
        }
    }

    private void save(Path file, Object data) {
        try {
            YamlFiles.write(file, data);
        } catch (IOException e) {
            logger.error("Failed to save {}", file, e);
        }
    }

    private void backUp(Path file) {
        Path backup = file.resolveSibling(file.getFileName() + ".broken-" + System.currentTimeMillis());
        try {
            Files.move(file, backup);
            logger.warn("Moved unreadable file to {}", backup);
        } catch (IOException e) {
            logger.error("Failed to back up {}", file, e);
        }
    }
}
