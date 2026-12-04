package com.bybobylab.playback;

/** What happens when a track or the queue ends. Stored in the settings as "off", "all" or "one". */
public enum RepeatMode {
    /** Play the queue once. */
    OFF("off"),
    /** Start the queue again after its last track. */
    ALL("all"),
    /** Repeat the current track until the user skips. */
    ONE("one");

    private final String settingValue;

    RepeatMode(String settingValue) { this.settingValue = settingValue; }

    public String settingValue() { return settingValue; }

    /** Parses a setting value; anything unknown is {@link #OFF}. */
    public static RepeatMode fromSetting(String value) {
        for (RepeatMode m : values()) if (m.settingValue.equalsIgnoreCase(value == null ? "" : value.strip())) return m;
        return OFF;
    }

    /** off -> all -> one -> off. */
    public RepeatMode next() { return values()[(ordinal() + 1) % values().length]; }
}
