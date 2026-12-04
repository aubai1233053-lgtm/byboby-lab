package com.bybobylab.settings;

import com.bybobylab.database.Database;
import com.bybobylab.database.Migration;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persistent key/value settings. Reads come from an in-memory copy and never block; writes update the
 * copy immediately and are stored on the database thread (write-behind), so settings can be changed from
 * the JavaFX thread while dragging a control. Keys are listed in {@link SettingKeys}.
 */
public final class SettingsService {
    private static final Logger LOG = Logger.getLogger(SettingsService.class.getName());

    public static final List<Migration> MIGRATIONS = List.of(
            new Migration("settings", 1, "settings table", "CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)"));

    private final Database db;
    private final ExecutorService writer;
    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final List<BiConsumer<String, String>> listeners = new CopyOnWriteArrayList<>();

    /** @param writer executor for write-behind persistence; null stores synchronously (tests). */
    public SettingsService(Database db, ExecutorService writer) {
        this.db = db;
        this.writer = writer;
        db.read(c -> {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT key, value FROM settings")) {
                while (rs.next()) values.put(rs.getString(1), rs.getString(2));
            }
            return null;
        });
    }

    public boolean contains(String key) { return values.containsKey(key); }

    public String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }

    public int getInt(String key, int fallback) {
        try {
            String v = values.get(key);
            return v == null ? fallback : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public double getDouble(String key, double fallback) {
        try {
            String v = values.get(key);
            double d = v == null ? fallback : Double.parseDouble(v.trim());
            return Double.isFinite(d) ? d : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public boolean getBoolean(String key, boolean fallback) {
        String v = values.get(key);
        return v == null ? fallback : "true".equalsIgnoreCase(v.trim());
    }

    public void put(String key, String value) {
        if (value == null) {
            remove(key);
            return;
        }
        String previous = values.put(key, value);
        if (value.equals(previous)) return;
        persist(key, value);
        for (BiConsumer<String, String> l : listeners) l.accept(key, value);
    }

    public void put(String key, int value) { put(key, Integer.toString(value)); }

    public void put(String key, double value) { put(key, Double.toString(value)); }

    public void put(String key, boolean value) { put(key, Boolean.toString(value)); }

    public void remove(String key) {
        if (values.remove(key) == null) return;
        persist(key, null);
        for (BiConsumer<String, String> l : listeners) l.accept(key, null);
    }

    /** Called with (key, newValue) after every change; newValue is null when a key was removed. Any thread. */
    public Runnable addListener(BiConsumer<String, String> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void persist(String key, String value) {
        Runnable job = () -> {
            try {
                db.write(c -> {
                    if (value == null) {
                        try (PreparedStatement ps = c.prepareStatement("DELETE FROM settings WHERE key = ?")) {
                            ps.setString(1, key);
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
                            ps.setString(1, key);
                            ps.setString(2, value);
                            ps.executeUpdate();
                        }
                    }
                });
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Could not store setting " + key, e);
            }
        };
        if (writer == null || writer.isShutdown()) job.run();
        else writer.execute(job);
    }
}
