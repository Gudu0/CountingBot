package org.gudu0.countingbot.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.gudu0.countingbot.util.ConsoleLog;

import java.io.IOException;
import java.nio.file.*;

public class TypedConfigStore<T> {
    private final Path path;
    private final ObjectMapper om;
    private final Class<T> type;
    private final java.util.function.Supplier<T> defaults;

    private T cfg;

    // True if the file exists but could not be read. While set, save() refuses to overwrite it.
    private boolean loadFailed = false;

    public TypedConfigStore(Path path, Class<T> type, java.util.function.Supplier<T> defaults) {
        this.path = path;
        this.type = type;
        this.defaults = defaults;
        this.om = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        om.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.cfg = loadOrNew();
    }

    public T cfg() { return cfg; }

    public synchronized void save() throws Exception {
        if (loadFailed) {
            throw new IOException(path + " could not be read at startup, so it will not be overwritten. Fix it and restart.");
        }
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        om.writeValue(tmp.toFile(), cfg);
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("TypedConfigStore", "Saved config to " + path);
        }
    }

    private T loadOrNew() {
        try {
            if (Files.exists(path)) {
                T loaded = om.readValue(path.toFile(), type);
                if (loaded == null) throw new IOException("file contains no data");
                ConsoleLog.info("TypedConfigStore", "Loaded config from " + path);
                return loaded;
            }
        } catch (Exception e) {
            loadFailed = true;
            ConsoleLog.error("TypedConfigStore", "Failed to load " + path + ". Using defaults, and changes to it"
                    + " will NOT be saved. Fix or restore it and restart. Cause: " + e.getMessage(), e);
            return defaults.get();
        }
        ConsoleLog.warn("TypedConfigStore", "Config missing: " + path + " (will use defaults until saved)");
        return defaults.get();
    }
}
