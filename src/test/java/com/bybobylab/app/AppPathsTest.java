package com.bybobylab.app;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The data folder of the old name (SONORA) is carried over to Byboby-lab on the first start. */
class AppPathsTest {
    @TempDir Path appData;

    private Path legacy() { return appData.resolve(AppPaths.LEGACY_HOME); }

    private Path home() { return appData.resolve("Byboby-lab"); }

    @Test
    void the_old_folder_is_copied_and_its_database_renamed() throws Exception {
        Files.createDirectories(legacy().resolve("impulse-responses"));
        Files.createDirectories(legacy().resolve("cache").resolve("artwork"));
        byte[] db = {1, 2, 3, 4};
        Files.write(legacy().resolve("sonora.db"), db);
        Files.write(legacy().resolve("sonora.db-wal"), new byte[] {9});
        Files.writeString(legacy().resolve("impulse-responses").resolve("My Cab.wav"), "ir");

        AppPaths.migrateLegacyHome(legacy(), home());
        AppPaths paths = new AppPaths(home());

        assertArrayEquals(db, Files.readAllBytes(paths.database()));
        assertEquals(home().resolve("bybobylab.db"), paths.database());
        assertTrue(Files.exists(home().resolve("bybobylab.db-wal")), "the write-ahead log goes with the database");
        assertEquals("ir", Files.readString(paths.impulseResponses().resolve("My Cab.wav")));
        assertTrue(Files.exists(legacy().resolve("sonora.db")), "the old folder is left as it was");
        assertFalse(Files.exists(appData.resolve("Byboby-lab.migrating")));
    }

    @Test
    void an_existing_new_folder_is_never_overwritten() throws Exception {
        Files.createDirectories(legacy());
        Files.write(legacy().resolve("sonora.db"), new byte[] {1});
        Files.createDirectories(home());
        Files.write(home().resolve("bybobylab.db"), new byte[] {7});

        AppPaths.migrateLegacyHome(legacy(), home());

        assertArrayEquals(new byte[] {7}, Files.readAllBytes(home().resolve("bybobylab.db")));
    }

    @Test
    void without_an_old_folder_nothing_happens() {
        AppPaths.migrateLegacyHome(legacy(), home());
        assertFalse(Files.exists(home()));
    }
}
