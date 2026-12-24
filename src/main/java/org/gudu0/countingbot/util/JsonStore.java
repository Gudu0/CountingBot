package org.gudu0.countingbot.util;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.*;

public class JsonStore<T> {
    public final Object lock = new Object();

    private final Path path;
    private final ObjectMapper om;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private final Class<T> type;
    private final java.util.function.Supplier<T> defaultSupplier;
    private final String nameForLogs;

    private volatile boolean dirty = false;

    // True if the file exists but could not be read. While set, nothing is ever written,
    // so a bad read can't replace the real data with defaults.
    private boolean loadFailed = false;

    @SuppressWarnings({"FieldMayBeFinal", "CanBeFinal"})
    private T value;

    public JsonStore(Path path, Class<T> type, java.util.function.Supplier<T> defaultSupplier, String nameForLogs) {
        this.path = path;
        this.type = type;
        this.defaultSupplier = defaultSupplier;
        this.nameForLogs = nameForLogs;

        this.om = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        om.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.value = loadOrNew();

        if (ConsoleLog.DEBUG) {
            ConsoleLog.debug("JsonStore", "Loaded " + nameForLogs + " from " + path.toString());
        }
    }

    public T get() {
        return value;
    }

    public void markDirty() {
        dirty = true;
    }

    public void startAutoFlush(long periodSeconds) {
        scheduler.scheduleAtFixedRate(this::tryFlush, periodSeconds, periodSeconds, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { flushNow(); } catch (Exception ignored) {}
            scheduler.shutdown();
        }));
    }

    public void tryFlush() {
        if (!dirty) return;
        try {
            flushNow();
        } catch (Exception e) {
            ConsoleLog.error("JsonStore", nameForLogs + " flush failed: " + e.getMessage(), e);
        }
    }

    public void flushNow() throws IOException {
        synchronized (lock) {
            if (!dirty || loadFailed) return;

            if (ConsoleLog.DEBUG) {
                ConsoleLog.debug("JsonStore", "Flushing " + nameForLogs + " -> " + path);
            }

            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");

            om.writeValue(tmp.toFile(), value);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

            dirty = false;

            if (ConsoleLog.DEBUG) {
                ConsoleLog.debug("JsonStore", "Flushed " + nameForLogs);
            }
        }
    }

    private T loadOrNew() {
        try {
            if (Files.exists(path)) {
                T loaded = om.readValue(path.toFile(), type);
                if (loaded == null) throw new IOException("file contains no data");
                return loaded;
            } else {
                ConsoleLog.warn("JsonStore", nameForLogs + " missing, creating default at " + path);
            }
        } catch (Exception e) {
            loadFailed = true;
            ConsoleLog.error("JsonStore", "Failed to load " + nameForLogs + ". Running on defaults, and changes to it"
                    + " will NOT be saved. Fix or restore " + path + " and restart. Cause: " + e.getMessage(), e);
        }
        return defaultSupplier.get();
    }
}
