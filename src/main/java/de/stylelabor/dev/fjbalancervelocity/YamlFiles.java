package de.stylelabor.dev.fjbalancervelocity;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class YamlFiles {

    private YamlFiles() {
    }

    /** @return the content, or null if the file is missing or empty */
    static Object read(Path file) throws IOException {
        return read(file, new Yaml());
    }

    static Object read(Path file, Yaml yaml) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        // Version 0.2 and older wrote UUIDs with a Java type tag, which newer SnakeYAML versions refuse to load
        return yaml.load(Files.readString(file).replace("!!java.util.UUID ", ""));
    }

    /** Writes to a temporary file first, so a crash can't leave a half-written file behind. */
    static void write(Path file, Object data) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, new Yaml().dump(data));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
