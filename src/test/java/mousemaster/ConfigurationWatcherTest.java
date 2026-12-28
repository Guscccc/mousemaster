package mousemaster;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConfigurationWatcherTest {

    @TempDir Path directory;

    @Test
    void acceptsInPlaceAndReplacementSavesAfterAnInvalidEdit() throws Exception {
        Path file = directory.resolve("mousemaster.properties");
        Files.writeString(file, "idle-mode.noop.test=+a");
        try (ConfigurationWatcher watcher = new ConfigurationWatcher(file)) {
            assertEquals(List.of("idle-mode.noop.test=+a"), watcher.read());
            Files.writeString(file, "idle-mode.noop.test=+notakey");
            List<String> badEdit = nextSave(watcher);
            assertThrows(IllegalArgumentException.class, () -> ConfigurationParser.parse(
                    badEdit, KeyboardLayout.keyboardLayout("00000409", null)));

            Files.writeString(file, "");
            assertNull(watcher.poll(System.nanoTime()));
            Path temporary = Files.writeString(directory.resolve("replacement.tmp"),
                    "idle-mode.noop.test=+b");
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            assertEquals(List.of("idle-mode.noop.test=+b"), nextSave(watcher));
            assertNull(watcher.poll(System.nanoTime()));
        }
    }

    private static List<String> nextSave(ConfigurationWatcher watcher) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime() - start < Duration.ofSeconds(5).toNanos()) {
            List<String> properties = watcher.poll(System.nanoTime());
            if (properties != null)
                return properties;
            Thread.sleep(10);
        }
        return fail("Configuration save was not observed");
    }
}
