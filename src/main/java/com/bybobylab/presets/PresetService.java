package com.bybobylab.presets;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.guitar.model.RigModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The preset library: the read-only built-in presets plus the user's own, with favourites, categories,
 * tags, search and {@code .bybobylabpreset} import / export.
 *
 * <p>User presets are kept in memory (they are small) and written through to SQLite on every change, so
 * reads are instant and safe on any thread. Every rig that enters the library is normalised against the
 * engine description; a user impulse response referenced by a rig is copied into Byboby-lab's own folder so
 * the preset does not depend on where the file came from.
 *
 * <p>Operations that are not allowed (changing a built-in preset, a name that is already taken) throw
 * {@link PresetException} with a message meant for the user.
 */
public final class PresetService {
    private static final Logger LOG = Logger.getLogger(PresetService.class.getName());

    /** An imported preset together with everything that had to be adjusted to make it valid here. */
    public record ImportResult(Preset preset, List<String> repairs) {}

    private final PresetRepository repository;
    private final EngineDescription description;
    private final ImpulseResponseStore impulseResponses;
    private final List<Preset> builtIns;
    private final List<String> builtInProblems;
    private final Map<String, Preset> user = new LinkedHashMap<>();
    private final Set<String> favourites = new LinkedHashSet<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    public PresetService(PresetRepository repository, EngineDescription description, ImpulseResponseStore impulseResponses) {
        this.repository = repository;
        this.description = description;
        this.impulseResponses = impulseResponses;
        BuiltInPresets.Loaded loaded = BuiltInPresets.load(description);
        this.builtIns = loaded.presets();
        this.builtInProblems = loaded.problems();
        favourites.addAll(repository.favourites());
        for (PresetRepository.Row row : repository.findAll()) {
            try {
                RigModel rig = RigModel.fromJson(row.rigJson());
                rig.normalise(description);
                user.put(row.id(), new Preset(row.id(), row.name(), row.category(), row.description(), row.tags(), false,
                        favourites.contains(row.id()), rig, row.modifiedAt()));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "The stored preset '" + row.name() + "' is unreadable and was skipped", e);
            }
        }
    }

    // ------------------------------------------------------------------ queries
    /** Every preset: built-in ones first (in their shipped order), then the user's by name. */
    public synchronized List<Preset> all() {
        List<Preset> list = new ArrayList<>(builtIns.size() + user.size());
        for (Preset p : builtIns) list.add(p.withFavourite(favourites.contains(p.id())));
        List<Preset> mine = new ArrayList<>(user.values());
        mine.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        list.addAll(mine);
        return list;
    }

    public List<Preset> builtIns() { return all().stream().filter(Preset::builtIn).toList(); }

    public List<Preset> userPresets() { return all().stream().filter(p -> !p.builtIn()).toList(); }

    public synchronized Optional<Preset> find(String id) {
        if (id == null || id.isEmpty()) return Optional.empty();
        Preset mine = user.get(id);
        if (mine != null) return Optional.of(mine);
        for (Preset p : builtIns) if (p.id().equals(id)) return Optional.of(p.withFavourite(favourites.contains(id)));
        return Optional.empty();
    }

    public Optional<Preset> findByName(String name) {
        if (name == null) return Optional.empty();
        String wanted = name.trim();
        return all().stream().filter(p -> p.name().equalsIgnoreCase(wanted)).findFirst();
    }

    /** Categories in use: those of the built-in presets in their shipped order, then further user categories. */
    public List<String> categories() {
        Set<String> ordered = new LinkedHashSet<>();
        Set<String> extra = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Preset p : all()) {
            if (p.category().isEmpty()) continue;
            if (p.builtIn()) ordered.add(p.category());
            else extra.add(p.category());
        }
        for (String c : extra) if (ordered.stream().noneMatch(c::equalsIgnoreCase)) ordered.add(c);
        return List.copyOf(ordered);
    }

    /**
     * Filters the library. Every word of {@code query} must occur in the preset's name, category,
     * description, tags or in the names of its pedals, amplifier or cabinet ("delay", "4x12", "fuzz").
     *
     * @param category       exact category (case-insensitive), or null / empty for all
     * @param favouritesOnly keep only presets the user marked
     */
    public List<Preset> search(String query, String category, boolean favouritesOnly) {
        String[] words = query == null ? new String[0] : query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<Preset> result = new ArrayList<>();
        for (Preset p : all()) {
            if (favouritesOnly && !p.favourite()) continue;
            if (category != null && !category.isEmpty() && !p.category().equalsIgnoreCase(category)) continue;
            String haystack = null;
            boolean match = true;
            for (String word : words) {
                if (word.isEmpty()) continue;
                if (haystack == null) haystack = searchText(p);
                if (!haystack.contains(word)) {
                    match = false;
                    break;
                }
            }
            if (match) result.add(p);
        }
        return result;
    }

    private String searchText(Preset p) {
        StringBuilder sb = new StringBuilder();
        sb.append(p.name()).append(' ').append(p.category()).append(' ').append(p.description()).append(' ').append(String.join(" ", p.tags()));
        sb.append(p.builtIn() ? " built-in factory" : " user");
        RigModel rig = p.rig();
        for (RigModel.Pedal pedal : rig.pedals) sb.append(' ').append(description.effect(pedal.type).map(EffectDesc::name).orElse(pedal.type));
        description.amp().models().stream().filter(m -> m.id().equals(rig.amp.model)).findFirst()
                .ifPresent(m -> sb.append(' ').append(m.name()).append(' ').append(m.category()));
        if (!rig.cab.irPath.isEmpty()) sb.append(" impulse response ir ").append(ImpulseResponseStore.displayName(rig.cab.irPath));
        else description.cabinet().models().stream().filter(m -> m.id().equals(rig.cab.model)).findFirst().ifPresent(m -> sb.append(' ').append(m.name()));
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** Problems found in the bundled preset resources (empty in a correct build). */
    public List<String> builtInProblems() { return builtInProblems; }

    public ImpulseResponseStore impulseResponses() { return impulseResponses; }

    /** The engine description rigs in this library are valid for. */
    public EngineDescription engineDescription() { return description; }

    // ------------------------------------------------------------------ changes
    /** Stores a new user preset. The name must not be taken. */
    public Preset create(String name, String category, String description, List<String> tags, RigModel rig) {
        Preset created;
        synchronized (this) {
            String clean = requireFreeName(name, null);
            created = store(new Preset(UUID.randomUUID().toString(), clean, category, description, cleanTags(tags), false, false,
                    adopt(rig, null), System.currentTimeMillis()), true);
        }
        fireChanged();
        return created;
    }

    /** Replaces the rig of a user preset ("Save"). */
    public Preset saveRig(String id, RigModel rig) {
        Preset saved;
        synchronized (this) {
            Preset p = requireUser(id, "overwritten");
            saved = store(new Preset(p.id(), p.name(), p.category(), p.description(), p.tags(), false, p.favourite(), adopt(rig, null),
                    System.currentTimeMillis()), false);
        }
        fireChanged();
        return saved;
    }

    public Preset rename(String id, String newName) {
        Preset renamed;
        synchronized (this) {
            Preset p = requireUser(id, "renamed");
            String clean = requireFreeName(newName, id);
            renamed = store(new Preset(p.id(), clean, p.category(), p.description(), p.tags(), false, p.favourite(), p.rig(),
                    System.currentTimeMillis()), false);
        }
        fireChanged();
        return renamed;
    }

    /** Changes category, description and tags of a user preset. */
    public Preset updateDetails(String id, String category, String description, List<String> tags) {
        Preset updated;
        synchronized (this) {
            Preset p = requireUser(id, "edited");
            updated = store(new Preset(p.id(), p.name(), category, description, cleanTags(tags), false, p.favourite(), p.rig(),
                    System.currentTimeMillis()), false);
        }
        fireChanged();
        return updated;
    }

    /**
     * Copies any preset - built-in ones too - into a new user preset.
     *
     * @param newName name of the copy; null or blank picks "<name> copy" (numbered if needed)
     */
    public Preset duplicate(String id, String newName) {
        Preset copy;
        synchronized (this) {
            Preset source = find(id).orElseThrow(() -> new PresetException("The preset no longer exists."));
            String name = newName == null || newName.isBlank() ? uniqueName(source.name() + " copy") : requireFreeName(newName, null);
            copy = store(new Preset(UUID.randomUUID().toString(), name, source.category(), source.description(), source.tags(), false, false,
                    source.rig(), System.currentTimeMillis()), true);
        }
        fireChanged();
        return copy;
    }

    public void delete(String id) {
        synchronized (this) {
            requireUser(id, "deleted");
            repository.delete(id);
            user.remove(id);
            favourites.remove(id);
        }
        fireChanged();
    }

    /** Marks or unmarks any preset as a favourite. */
    public void setFavourite(String id, boolean favourite) {
        synchronized (this) {
            Preset p = find(id).orElseThrow(() -> new PresetException("The preset no longer exists."));
            if (p.favourite() == favourite) return;
            repository.setFavourite(id, favourite);
            if (favourite) favourites.add(id);
            else favourites.remove(id);
            if (!p.builtIn()) user.put(id, p.withFavourite(favourite));
        }
        fireChanged();
    }

    /** A name that no preset uses yet: {@code base}, or "base 2", "base 3", ... */
    public synchronized String uniqueName(String base) {
        String stem = base == null || base.isBlank() ? "New preset" : base.trim();
        if (nameIsFree(stem, null)) return stem;
        for (int n = 2; ; n++) if (nameIsFree(stem + " " + n, null)) return stem + " " + n;
    }

    // ------------------------------------------------------------------ files
    /** Writes any preset to a {@code .bybobylabpreset} file. */
    public void exportPreset(String id, Path file) throws IOException {
        Preset p = find(id).orElseThrow(() -> new PresetException("The preset no longer exists."));
        PresetFile.write(file, new PresetFile.Content(p.name(), p.category(), p.description(), p.tags(), p.rig()));
    }

    /**
     * Reads a {@code .bybobylabpreset} file into a new user preset. The rig is validated and normalised; a
     * name that is already taken gets a number; an impulse response is copied into Byboby-lab's folder or,
     * when its file is not on this computer, replaced by the built-in cabinet. Everything that was
     * adjusted is listed in the result.
     *
     * @throws PresetException when the file is not a readable preset
     */
    public ImportResult importPreset(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) throw new PresetException("The preset file was not found: " + file);
        PresetFile.Parsed parsed = PresetFile.read(file, description);
        List<String> repairs = new ArrayList<>(parsed.repairs());
        PresetFile.Content c = parsed.content();
        Preset created;
        synchronized (this) {
            String name = uniqueName(c.name());
            if (!name.equals(c.name())) repairs.add("A preset named \"" + c.name() + "\" already exists; imported as \"" + name + "\"");
            created = store(new Preset(UUID.randomUUID().toString(), name, c.category(), c.description(), cleanTags(c.tags()), false, false,
                    adopt(c.rig(), repairs), System.currentTimeMillis()), true);
        }
        fireChanged();
        return new ImportResult(created, List.copyOf(repairs));
    }

    /** Copies a user impulse response into Byboby-lab's folder and returns the path rigs should store. */
    public Path importImpulseResponse(Path source) throws IOException { return impulseResponses.importFile(source); }

    // ------------------------------------------------------------------ listeners
    /** Called (on the changing thread) after the library changed. Run the returned handle to unsubscribe. */
    public Runnable addChangeListener(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** A counter that goes up with every change of the library (a cheap way for views to notice that they are out of date). */
    public long revision() { return revision.get(); }

    private void fireChanged() {
        revision.incrementAndGet();
        for (Runnable l : listeners) {
            try {
                l.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "A preset listener failed", e);
            }
        }
    }

    // ------------------------------------------------------------------ internals
    private Preset store(Preset p, boolean isNew) {
        PresetRepository.Row row = new PresetRepository.Row(p.id(), p.name(), p.category(), p.description(), p.tags(), p.rig().toJson(),
                p.modifiedAt(), p.modifiedAt());
        if (isNew) repository.insert(row);
        else if (!repository.update(row)) throw new PresetException("The preset no longer exists.");
        user.put(p.id(), p);
        return p;
    }

    private Preset requireUser(String id, String verb) {
        Preset p = find(id).orElseThrow(() -> new PresetException("The preset no longer exists."));
        if (p.builtIn()) throw new PresetException("Built-in presets cannot be " + verb + ". Duplicate \"" + p.name() + "\" to get your own copy.");
        return p;
    }

    private String requireFreeName(String name, String exceptId) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) throw new PresetException("A preset needs a name.");
        if (clean.length() > 80) throw new PresetException("Preset names can be at most 80 characters long.");
        if (!nameIsFree(clean, exceptId)) throw new PresetException("A preset named \"" + clean + "\" already exists.");
        return clean;
    }

    private boolean nameIsFree(String name, String exceptId) {
        for (Preset p : builtIns) if (p.name().equalsIgnoreCase(name)) return false;
        for (Preset p : user.values()) if (p.name().equalsIgnoreCase(name) && !p.id().equals(exceptId)) return false;
        return true;
    }

    private static List<String> cleanTags(List<String> tags) {
        List<String> clean = new ArrayList<>();
        if (tags != null) {
            for (String t : tags) {
                String tag = t == null ? "" : t.trim();
                if (!tag.isEmpty() && clean.stream().noneMatch(tag::equalsIgnoreCase)) clean.add(tag);
            }
        }
        return clean;
    }

    /**
     * A normalised private copy of a rig whose impulse response (if any) lives in Byboby-lab's folder.
     * {@code notes} receives a line for everything that was changed; null to ignore.
     */
    private RigModel adopt(RigModel source, List<String> notes) {
        RigModel rig = source.copy();
        List<String> repairs = rig.normalise(description);
        if (notes != null) notes.addAll(repairs);
        String ir = rig.cab.irPath;
        if (!ir.isEmpty()) {
            String fileName = ImpulseResponseStore.fileName(ir);
            Path path = null;
            try {
                path = Path.of(ir);
            } catch (RuntimeException invalid) {
                // a path written on another system; fall through to the lookup by file name
            }
            try {
                if (path != null && Files.isRegularFile(path)) {
                    rig.cab.irPath = impulseResponses.importFile(path).toString();
                } else {
                    Optional<Path> local = impulseResponses.findByFileName(fileName);
                    if (local.isPresent()) {
                        rig.cab.irPath = local.get().toString();
                        if (notes != null) notes.add("The impulse response \"" + fileName + "\" was found in Byboby-lab's impulse response folder and relinked");
                    } else {
                        rig.cab.irPath = "";
                        if (notes != null) {
                            notes.add("The impulse response \"" + fileName + "\" is not on this computer; the built-in cabinet is used instead");
                        }
                    }
                }
            } catch (IOException | PresetException e) {
                rig.cab.irPath = "";
                if (notes != null) notes.add("The impulse response \"" + fileName + "\" could not be copied (" + e.getMessage() + "); the built-in cabinet is used instead");
            }
        }
        return rig;
    }
}
