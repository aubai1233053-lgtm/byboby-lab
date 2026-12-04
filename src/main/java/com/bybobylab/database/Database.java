package com.bybobylab.database;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;

/**
 * The application's SQLite database: one connection, guarded by a lock, shared by every repository.
 *
 * <p>Use {@link #read} for queries and {@link #write} for changes (each write runs in a transaction and is
 * rolled back if the callback throws). Callbacks receive the connection and must not keep it. The lock is
 * re-entrant, so repositories may call each other inside a write. Never call this from the audio engine's
 * real-time thread - nothing on the Java side runs there, so that cannot happen by accident.
 */
public final class Database implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Database.class.getName());

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    public interface SqlAction {
        void run(Connection connection) throws SQLException;
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Connection connection;
    private final Path file;
    private int writeDepth;

    /** Opens (creating if needed) the database file. Pass null for a private in-memory database (tests). */
    public Database(Path file) {
        this.file = file;
        try {
            if (file != null && file.getParent() != null) Files.createDirectories(file.getParent());
            connection = DriverManager.getConnection(file == null ? "jdbc:sqlite::memory:" : "jdbc:sqlite:" + file.toAbsolutePath());
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA foreign_keys = ON");
                st.execute("PRAGMA busy_timeout = 5000");
                if (file != null) {
                    st.execute("PRAGMA journal_mode = WAL");
                    st.execute("PRAGMA synchronous = NORMAL");
                }
                st.execute("CREATE TABLE IF NOT EXISTS schema_migrations (module TEXT NOT NULL, version INTEGER NOT NULL, "
                        + "description TEXT NOT NULL, applied_at INTEGER NOT NULL, PRIMARY KEY (module, version))");
            }
        } catch (Exception e) {
            throw new DatabaseException("Cannot open the database" + (file == null ? "" : " at " + file), e);
        }
    }

    public static Database inMemory() { return new Database(null); }

    public Path file() { return file; }

    /** Applies every migration that has not been applied yet, module by module in version order. */
    public void migrate(List<Migration> migrations) {
        write(c -> {
            Map<String, Integer> applied = new HashMap<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT module, MAX(version) FROM schema_migrations GROUP BY module")) {
                while (rs.next()) applied.put(rs.getString(1), rs.getInt(2));
            }
            List<Migration> ordered = new ArrayList<>(migrations);
            ordered.sort(Comparator.comparing(Migration::module).thenComparingInt(Migration::version));
            for (Migration m : ordered) {
                if (m.version() <= applied.getOrDefault(m.module(), 0)) continue;
                try (Statement st = c.createStatement()) {
                    for (String sql : m.statements()) st.execute(sql);
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO schema_migrations (module, version, description, applied_at) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, m.module());
                    ps.setInt(2, m.version());
                    ps.setString(3, m.description());
                    ps.setLong(4, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                applied.put(m.module(), m.version());
                LOG.info(() -> "Applied migration " + m.module() + " v" + m.version() + ": " + m.description());
            }
        });
    }

    /** Version of the newest applied migration of a module (0 if none). */
    public int schemaVersion(String module) {
        return read(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(version), 0) FROM schema_migrations WHERE module = ?")) {
                ps.setString(1, module);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public <T> T read(SqlFunction<T> work) {
        lock.lock();
        try {
            return work.apply(connection);
        } catch (SQLException e) {
            throw new DatabaseException(e.getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    /** Runs {@code work} in a transaction and returns its result. Nested writes join the outer transaction. */
    public <T> T writeReturning(SqlFunction<T> work) {
        lock.lock();
        try {
            boolean outermost = writeDepth == 0;
            if (outermost) connection.setAutoCommit(false);
            writeDepth++;
            try {
                T result = work.apply(connection);
                if (outermost) connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                if (outermost) connection.rollback();
                throw e;
            } finally {
                writeDepth--;
                if (outermost) connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new DatabaseException(e.getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    public void write(SqlAction work) {
        writeReturning(c -> {
            work.run(c);
            return null;
        });
    }

    @Override
    public void close() {
        lock.lock();
        try {
            if (!connection.isClosed()) connection.close();
        } catch (SQLException e) {
            LOG.warning("Closing the database failed: " + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    public static final class DatabaseException extends RuntimeException {
        public DatabaseException(String message, Throwable cause) { super(message, cause); }
    }
}
