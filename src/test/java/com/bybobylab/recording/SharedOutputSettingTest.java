package com.bybobylab.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.DeviceConfig;
import com.bybobylab.audio.AudioTypes.OpenResult;
import com.bybobylab.core.AppExecutors;
import com.bybobylab.core.EventBus;
import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** "Exclusive input, shared output": the choice reaches the engine and survives a restart. */
class SharedOutputSettingTest {
    @TempDir Path dir;

    @Test
    void theSharedOutputChoiceIsSentToTheEngineAndRemembered() {
        EngineStub stub = new EngineStub().on("openDevice", a -> new OpenResult(true, ""));
        try (Database db = new Database(dir.resolve("bybobylab.db")); AppExecutors executors = new AppExecutors()) {
            db.migrate(SettingsService.MIGRATIONS);
            SettingsService settings = new SettingsService(db, null);
            AudioDeviceService devices = new AudioDeviceService(stub.engine, settings, new EventBus(), executors);
            assertTrue(devices.apply(new DeviceConfig("wasapi", "in", "out", true, 48000, 256, true)).join().ok());

            DeviceConfig sent = (DeviceConfig) stub.last("openDevice").arg(0);
            assertTrue(sent.exclusive());
            assertTrue(sent.sharedOutput());
            assertTrue(settings.getBoolean(SettingKeys.AUDIO_SHARED_OUTPUT, false));

            AudioDeviceService restarted = new AudioDeviceService(stub.engine, settings, new EventBus(), executors);
            DeviceConfig restored = restarted.wantedConfig().orElseThrow();
            assertEquals(sent, restored);

            // the plain exclusive choice turns it off again
            assertTrue(devices.apply(new DeviceConfig("wasapi", "in", "out", true, 48000, 256)).join().ok());
            assertFalse(settings.getBoolean(SettingKeys.AUDIO_SHARED_OUTPUT, true));
        }
    }
}
