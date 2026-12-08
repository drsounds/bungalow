package se.spacify.cache;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Global stale-while-revalidate cache of view data, persisted as {@code .json}
 * files under {@code ~/.spacify/cache/json}. Anything that loads data for a view
 * (a MusicBrainz query, a merged search result list) stores the raw JSON here under
 * a stable key; the next time the same view is opened the previous — possibly
 * stale — result is shown instantly while the fresh one loads, and then replaced.
 *
 * <p>Entries are kept in memory and mirrored to disk (one file per key, written
 * atomically on a background thread) so they survive restarts. There is no expiry:
 * staleness is the point, the caller always revalidates.
 *
 * <p>A fetch routine written against the cache can be re-run in <em>cache-only</em>
 * mode with {@link #cacheOnly(Supplier)} — inside it {@link #isCacheOnly()} is true
 * and network-backed code is expected to answer from the cache or not at all. That
 * lets a view reuse its normal fetch code to paint the stale result.
 */
public final class JsonCache {

    /** One cached payload and when it was fetched (epoch millis). */
    public record Entry(String key, long fetchedAt, JsonElement data) {}

    private static final Gson GSON = new Gson();
    private static final JsonCache INSTANCE =
        new JsonCache(Path.of(System.getProperty("user.home"), ".spacify", "cache", "json"));

    /** The application-wide cache. */
    public static JsonCache get() { return INSTANCE; }

    private static final ThreadLocal<Boolean> CACHE_ONLY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final Path dir;
    private final Map<String, Entry> memory = new ConcurrentHashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "json-cache-writer");
        t.setDaemon(true);
        return t;
    });

    public JsonCache(Path dir) {
        this.dir = dir;
    }

    // ── Cache-only mode ─────────────────────────────────────────────────────────

    /** Run {@code body} with {@link #isCacheOnly()} true on this thread. */
    public static <T> T cacheOnly(Supplier<T> body) {
        boolean prev = CACHE_ONLY.get();
        CACHE_ONLY.set(Boolean.TRUE);
        try {
            return body.get();
        } finally {
            CACHE_ONLY.set(prev);
        }
    }

    /** True while inside {@link #cacheOnly}: answer from the cache, do no I/O. */
    public static boolean isCacheOnly() { return CACHE_ONLY.get(); }

    // ── Access ──────────────────────────────────────────────────────────────────

    /** The cached entry for {@code key}, or {@code null}. Reads disk on a memory miss. */
    public Entry get(String key) {
        if (key == null) return null;
        Entry e = memory.get(key);
        if (e != null) return e;
        e = readDisk(key);
        if (e != null) memory.put(key, e);
        return e;
    }

    /** Convenience: the cached JSON data for {@code key}, or {@code null}. */
    public JsonElement data(String key) {
        Entry e = get(key);
        return e != null ? e.data() : null;
    }

    /** Store {@code data} under {@code key}, replacing any previous value. */
    public void put(String key, JsonElement data) {
        if (key == null || data == null) return;
        Entry e = new Entry(key, System.currentTimeMillis(), data);
        memory.put(key, e);
        writer.execute(() -> writeDisk(e));
    }

    /** Drop one entry (memory and disk). */
    public void remove(String key) {
        memory.remove(key);
        try { Files.deleteIfExists(fileFor(key)); } catch (IOException ignored) {}
    }

    /** Block until queued disk writes have finished (used by tests and shutdown). */
    public void flush() {
        try { writer.submit(() -> {}).get(); } catch (Exception ignored) {}
    }

    // ── Disk ────────────────────────────────────────────────────────────────────

    private Path fileFor(String key) {
        return dir.resolve(sha256(key) + ".json");
    }

    private Entry readDisk(String key) {
        try {
            Path f = fileFor(key);
            if (!Files.isRegularFile(f)) return null;
            JsonObject o = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!key.equals(o.get("key").getAsString())) return null;   // hash collision guard
            return new Entry(key, o.get("fetchedAt").getAsLong(), o.get("data"));
        } catch (Exception e) {
            return null;
        }
    }

    private void writeDisk(Entry e) {
        try {
            Files.createDirectories(dir);
            JsonObject o = new JsonObject();
            o.addProperty("key", e.key());
            o.addProperty("fetchedAt", e.fetchedAt());
            o.add("data", e.data());
            Path target = fileFor(e.key());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(o), StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) {
            // A failed cache write only costs a future cache miss.
        }
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
