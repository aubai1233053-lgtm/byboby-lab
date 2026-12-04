package com.bybobylab.projects;

import com.bybobylab.guitar.model.RigModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * One audio track of a project: its mixer settings, an optional insert rig (track effects / re-amping in
 * place) and its clips in no particular order.
 */
public final class Track {
    /** Colours given to new tracks in turn (accent colours of the studio theme). */
    public static final List<String> PALETTE = List.of("#1ea7ff", "#2de2e6", "#35d68a", "#f5b83d", "#ff7a59", "#b58cff", "#ff5fa2", "#8fd14f");

    public String id = UUID.randomUUID().toString();
    public String name = "Track";
    /** Web colour ("#rrggbb"). */
    public String color = PALETTE.get(0);
    /** Fader level in dB; -80 or lower is silence, at most +12. */
    public double gainDb;
    /** -1 (left) .. +1 (right). */
    public double pan;
    public boolean mute;
    public boolean solo;
    /** The track the next recording goes to. At most one track is armed. */
    public boolean armed;
    /** Record device inputs 1+2 as a stereo file (without the guitar rig) instead of the selected input channel. */
    public boolean stereoInput;
    /** Insert effects of the track, or null. */
    public RigModel rig;
    /** Bypass switch of the insert rig. */
    public boolean rigEnabled = true;
    public List<Clip> clips = new ArrayList<>();

    public Optional<Clip> clip(String clipId) {
        for (Clip c : clips) if (c.id.equals(clipId)) return Optional.of(c);
        return Optional.empty();
    }

    /** Clips that are heard and shown (inactive takes left out). */
    public List<Clip> activeClips() {
        List<Clip> list = new ArrayList<>();
        for (Clip c : clips) if (!c.muted) list.add(c);
        return list;
    }

    /** Every take of a group on this track, ordered by take number. */
    public List<Clip> takeGroup(String groupId) {
        List<Clip> list = new ArrayList<>();
        if (groupId == null || groupId.isBlank()) return list;
        for (Clip c : clips) if (groupId.equals(c.takeGroup)) list.add(c);
        list.sort((a, b) -> Integer.compare(a.takeNumber, b.takeNumber));
        return list;
    }

    public boolean hasActiveRig() { return rig != null && rigEnabled; }

    /** A deep copy, including ids. */
    public Track copy() {
        Track t = new Track();
        t.assignSettings(this);
        for (Clip c : clips) t.clips.add(c.copy());
        return t;
    }

    /** Makes every field of this track except its clip list equal to {@code other} (the rig is copied). */
    public void assignSettings(Track other) {
        id = other.id;
        name = other.name;
        color = other.color;
        gainDb = other.gainDb;
        pan = other.pan;
        mute = other.mute;
        solo = other.solo;
        armed = other.armed;
        stereoInput = other.stereoInput;
        rig = other.rig == null ? null : other.rig.copy();
        rigEnabled = other.rigEnabled;
    }
}
