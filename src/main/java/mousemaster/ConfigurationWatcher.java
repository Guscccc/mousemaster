package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Watch both the configured file and the target of a configuration symlink. */
final class ConfigurationWatcher implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(ConfigurationWatcher.class);
    private static final long SAVE_DELAY_NANOS = Duration.ofMillis(150).toNanos();
    private final Path configurationPath;
    private final WatchService watchService;
    private final Set<Path> watchedConfigurationPaths;
    private long reloadAt;
    private int readAttempts;

    ConfigurationWatcher(Path configurationPath) throws IOException {
        this.configurationPath = configurationPath;
        Path absoluteConfigurationPath = configurationPath.toAbsolutePath().normalize();
        Set<Path> configurationPaths = new LinkedHashSet<>();
        configurationPaths.add(absoluteConfigurationPath);
        // A configuration symlink is convenient for keeping the user's file outside the
        // runtime directory. Edits happen in the target's directory, though, so watching only
        // the symlink's parent misses them.
        try {
            configurationPaths.add(absoluteConfigurationPath.toRealPath());
        }
        catch (IOException e) {
            logger.debug("Unable to resolve configuration path " + absoluteConfigurationPath, e);
        }
        watchedConfigurationPaths = Set.copyOf(configurationPaths);
        Set<Path> configurationDirectories = new LinkedHashSet<>();
        for (Path path : configurationPaths)
            configurationDirectories.add(path.getParent());
        watchService = configurationPath.getFileSystem().newWatchService();
        try {
            for (Path parent : configurationDirectories)
                parent.register(watchService,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE);
        }
        catch (IOException | RuntimeException e) {
            watchService.close();
            throw e;
        }
    }

    List<String> read() throws IOException {
        try (var reader = Files.newBufferedReader(configurationPath)) {
            return PropertiesReader.readPropertiesFile(reader);
        }
    }

    /** Return one complete save, or null if there is no new file ready to read. */
    List<String> poll(long now) throws IOException {
        for (WatchKey key; (key = watchService.poll()) != null; ) {
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() != StandardWatchEventKinds.OVERFLOW) {
                    Path changedPath = ((Path) key.watchable()).resolve((Path) event.context())
                            .toAbsolutePath().normalize();
                    if (!watchedConfigurationPaths.contains(changedPath))
                        continue;
                }
                // Editors can truncate, write and rename across several event-loop ticks.
                reloadAt = now + SAVE_DELAY_NANOS;
                readAttempts = 3;
            }
            key.reset();
        }
        if (readAttempts == 0 || now - reloadAt < 0)
            return null;
        try {
            List<String> properties = read();
            readAttempts = 0;
            return properties;
        }
        catch (IOException e) {
            // A Windows editor can still own the file after the last notification.
            if (--readAttempts == 0)
                throw e;
            reloadAt = now + SAVE_DELAY_NANOS;
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        watchService.close();
    }
}
