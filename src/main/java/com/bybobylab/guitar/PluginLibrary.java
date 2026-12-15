package com.bybobylab.guitar;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.PluginInfo;
import com.bybobylab.audio.AudioTypes.PluginScan;
import com.bybobylab.core.Json;
import com.bybobylab.settings.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The VST3 effects installed on this PC, as found by the last scan. The list is kept in the settings, so
 * the pedal browser can show it at once; a scan (which loads every plugin file once) runs only when the
 * user asks for it, or the first time plugins are looked at.
 *
 * <p>Thread-safe. {@link #scan} blocks for a few seconds; call it from a worker thread.
 */
public final class PluginLibrary {
    /** Settings key of the last scan result (a JSON array of plugins). */
    public static final String SETTING_SCAN = "guitar.plugins.scan";

    private final AudioEngine engine;
    private final SettingsService settings;
    private volatile List<PluginInfo> plugins;
    private volatile boolean scanned;

    public PluginLibrary(AudioEngine engine, SettingsService settings) {
        this.engine = engine;
        this.settings = settings;
        List<PluginInfo> stored = new ArrayList<>();
        JsonNode node = Json.parse(settings.getString(SETTING_SCAN, ""));
        if (node.isArray()) {
            scanned = true;
            for (JsonNode p : node) {
                try {
                    stored.add(Json.convert(p, PluginInfo.class));
                } catch (RuntimeException ignored) {
                    // an unreadable entry is dropped; the next scan replaces the list anyway
                }
            }
        }
        plugins = List.copyOf(stored);
    }

    /** True when this version of Byboby-lab can run plugins at all. */
    public boolean available() { return engine.pluginHostingAvailable(); }

    /** True once a scan has run (on this PC, ever). */
    public boolean scanned() { return scanned; }

    /** The plugins found by the last scan, by name. */
    public List<PluginInfo> plugins() { return plugins; }

    /**
     * Looks for VST3 effects in the standard folders ({@code Common Files\VST3}) and stores what it finds.
     * Blocking.
     */
    public PluginScan scan() {
        PluginScan result = engine.pluginScan(List.of());
        if (!result.error().isEmpty()) return result;
        List<PluginInfo> found = new ArrayList<>(result.plugins());
        found.sort(Comparator.comparing((PluginInfo p) -> p.name().toLowerCase(Locale.ROOT)).thenComparing(PluginInfo::vendor));
        plugins = List.copyOf(found);
        scanned = true;
        ArrayNode stored = Json.MAPPER.createArrayNode();
        for (PluginInfo p : found) stored.add(Json.MAPPER.valueToTree(p));
        settings.put(SETTING_SCAN, stored.toString());
        return new PluginScan(found, result.failed(), "");
    }

    /**
     * True for plugins that are whole guitar rigs (amplifier and cabinet included), going by what they say
     * about themselves and by the well-known names. Adding one switches Byboby-lab's own amplifier and
     * cabinet off, so the guitar is not amplified twice.
     */
    public static boolean isAmpSimulator(PluginInfo p) {
        String sub = p.subCategories().toLowerCase(Locale.ROOT), name = (p.name() + " " + p.vendor()).toLowerCase(Locale.ROOT);
        if (sub.contains("amp") || sub.contains("guitar")) return true;
        for (String known : new String[] {"th-u", "amplitube", "bias fx", "guitar rig", "tone3000", "neural dsp", "helix native", "tonex"})
            if (name.contains(known)) return true;
        return false;
    }
}
