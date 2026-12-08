package se.spacify.cache;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import se.spacify.app.catalogue.service.MusicCatalogueService;
import se.spacify.app.music.model.Recording;
import se.spacify.app.music.net.MusikUri;
import se.spacify.app.youtube.YouTubeUris;
import se.spacify.ui.MainWindow;

import javax.swing.SwingUtilities;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Global registry of URI-addressed entities seen in results — recordings keyed by
 * {@code musik:isrc:…}, releases by {@code musik:upc:…}, artists by
 * {@code musik:isni:…}, YouTube videos by their watch link, and so on. Services
 * ({@code MusicBrainzService}, the YouTube search, the library) {@link #register}
 * what they return, so when a bare URI later shows up somewhere — a row dragged into
 * a playlist, a URI pasted from the clipboard — {@link #describe} can show its full
 * details (title, artist, release, duration) instead of just the URI.
 *
 * <p>The registry persists to {@code ~/.spacify/cache/entities.json}. For an unknown
 * {@code musik:isrc:} URI, {@link #resolveAsync} asks the catalogue services once in
 * the background and registers the answer, notifying {@link #addListener listeners}
 * on the EDT so views can refresh.
 */
public final class EntityRegistry {

    /** Everything known about one URI. Any field except {@code uri} may be null/0. */
    public record Entity(String uri, String kind, String title, String artist, String release,
                         String version, long durationMs, String source, String isrc) {

        /** Same entity with blank fields filled from {@code other} (this wins on conflicts). */
        Entity merge(Entity other) {
            if (other == null) return this;
            return new Entity(uri, pick(kind, other.kind), pick(title, other.title), pick(artist, other.artist),
                pick(release, other.release), pick(version, other.version),
                durationMs > 0 ? durationMs : other.durationMs, pick(source, other.source), pick(isrc, other.isrc));
        }

        private static String pick(String a, String b) { return a != null && !a.isBlank() ? a : b; }
    }

    private static final EntityRegistry INSTANCE =
        new EntityRegistry(Path.of(System.getProperty("user.home"), ".spacify", "cache", "entities.json"));

    public static EntityRegistry get() { return INSTANCE; }

    private final Path file;
    private final Gson gson = new GsonBuilder().create();
    private final Map<String, Entity> entities = new ConcurrentHashMap<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> resolving = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "entity-registry");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> pendingSave;
    private volatile boolean loaded;

    public EntityRegistry(Path file) {
        this.file = file;
    }

    // ── Keys ────────────────────────────────────────────────────────────────────

    /** The canonical registry key for a URI: normalised musik:, canonical YouTube link, else trimmed. */
    public static String key(String uri) {
        if (uri == null) return null;
        String s = uri.trim();
        if (s.isEmpty()) return null;
        MusikUri m = MusikUri.parse(s);
        if (m != null) {
            try { return m.toString(); } catch (RuntimeException e) { return s; }
        }
        return YouTubeUris.canonical(s);
    }

    /** The portable URI for a recording: {@code musik:isrc:…}, else the {@code musik:track?…} name form. */
    public static String uriOf(Recording rec) {
        if (rec == null) return null;
        if (rec.getIsrc() != null && !rec.getIsrc().isBlank()) return MusikUri.isrc(rec.getIsrc()).toString();
        if (rec.getName() == null || rec.getName().isBlank()) return null;
        return MusikUri.recording(rec.getArtistNames(), null, 0, rec.getName(), null).toString();
    }

    // ── Registration ────────────────────────────────────────────────────────────

    /** Record (merging with anything already known) and notify listeners if it changed. */
    public void register(Entity e) {
        if (e == null) return;
        String k = key(e.uri());
        if (k == null) return;
        ensureLoaded();
        Entity fresh = new Entity(k, e.kind(), e.title(), e.artist(), e.release(), e.version(),
            e.durationMs(), e.source(), e.isrc());
        Entity merged = fresh.merge(entities.get(k));
        if (merged.equals(entities.get(k))) return;
        entities.put(k, merged);
        scheduleSave();
        fireChanged();
    }

    /** Register a track-like entity. */
    public void registerTrack(String uri, String title, String artist, String release,
                              String version, long durationMs, String source, String isrc) {
        register(new Entity(uri, "track", title, artist, release, version, durationMs, source, isrc));
    }

    // ── Lookup ──────────────────────────────────────────────────────────────────

    /** The registered entity for {@code uri}, or {@code null}. */
    public Entity find(String uri) {
        String k = key(uri);
        if (k == null) return null;
        ensureLoaded();
        return entities.get(k);
    }

    /**
     * Best-known details for {@code uri}: the registered entity, else whatever the
     * {@code musik:} name form itself spells out (artist / release / recording), else
     * {@code null}. Never touches the network; see {@link #resolveAsync}.
     */
    public Entity describe(String uri) {
        Entity known = find(uri);
        if (known != null && known.title() != null && !known.title().isBlank()) return known;
        MusikUri m = MusikUri.parse(uri);
        if (m == null) return known;
        Entity fromUri = switch (m.kind()) {
            case RECORDING -> new Entity(uri, "track", m.recording(), m.artist(), m.release(),
                m.version(), 0, null, null);
            case RELEASE   -> new Entity(uri, "release", m.release(), m.artist(), m.release(), null, 0, null, null);
            case ARTIST    -> new Entity(uri, "artist", m.artist(), m.artist(), null, null, 0, null, null);
            default        -> null;
        };
        return known != null ? known.merge(fromUri) : fromUri;
    }

    /**
     * If {@code uri} is a {@code musik:isrc:} the registry knows nothing about, look
     * it up on the catalogue services in the background and register the answer
     * (once per URI). Listeners fire on the EDT when something new arrives.
     */
    public void resolveAsync(String uri) {
        String k = key(uri);
        String isrc = MusikUri.isrcOf(uri);
        if (k == null || isrc == null) return;
        Entity known = find(k);
        if (known != null && known.title() != null && !known.title().isBlank()) return;
        if (!resolving.add(k)) return;
        exec.execute(() -> {
            try {
                MainWindow mw = MainWindow.getInstance();
                if (mw == null) return;
                for (MusicCatalogueService svc : mw.getServiceManager().getServices(MusicCatalogueService.class)) {
                    Recording r;
                    try { r = svc.getRecordingByIsrc(isrc); } catch (Exception ex) { continue; }
                    if (r == null) continue;
                    registerTrack(k, r.getName(), r.getArtistNames(), null, null,
                        r.getDurationMs(), svc.getName(), isrc);
                    return;
                }
            } finally {
                // Leave k in `resolving` when it succeeded; on a miss allow a later retry.
                Entity now = find(k);
                if (now == null || now.title() == null) resolving.remove(k);
            }
        });
    }

    // ── Listeners ───────────────────────────────────────────────────────────────

    /** Notified (on the EDT) whenever an entity is added or gains detail. */
    public void addListener(Runnable r)    { listeners.add(r); }
    public void removeListener(Runnable r) { listeners.remove(r); }

    private void fireChanged() {
        if (listeners.isEmpty()) return;
        SwingUtilities.invokeLater(() -> { for (Runnable r : listeners) r.run(); });
    }

    // ── Persistence ─────────────────────────────────────────────────────────────

    private synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            if (!Files.isRegularFile(file)) return;
            JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!root.isJsonArray()) return;
            for (JsonElement el : root.getAsJsonArray()) {
                Entity e = gson.fromJson(el, Entity.class);
                if (e != null && e.uri() != null) entities.putIfAbsent(e.uri(), e);
            }
        } catch (Exception ignored) {
            // A corrupt registry file just starts empty.
        }
    }

    private synchronized void scheduleSave() {
        if (pendingSave != null) pendingSave.cancel(false);
        pendingSave = exec.schedule(this::saveNow, 2, TimeUnit.SECONDS);
    }

    /** Write the registry to disk now. */
    public synchronized void saveNow() {
        try {
            Files.createDirectories(file.getParent());
            JsonArray arr = new JsonArray();
            for (Entity e : entities.values()) arr.add(gson.toJsonTree(e));
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(arr), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) {
            // best effort
        }
    }

    /** Number of known entities (diagnostics/tests). */
    public int size() {
        ensureLoaded();
        return entities.size();
    }
}
