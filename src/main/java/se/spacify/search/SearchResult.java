package se.spacify.search;

import com.google.gson.JsonObject;

/**
 * One hit returned by a {@link SearchProvider}. Typed by its {@link EntityKind}
 * (which section it appears under) and carrying a {@code uri} that is activated
 * on click — navigated to a view. {@code source} names the contributing
 * service (Library / MusicBrainz / YouTube …) for a badge.
 *
 * <p>Song-like hits (recordings, tracks, videos) additionally carry the metadata
 * the search view uses to merge the same song found on several services into one
 * entry: {@code artist}, {@code release}, {@code version}, a standard {@code isrc}
 * identifier when the source has one, and a {@code playUri} — the portable or
 * service-specific URI that is played, and put in a playlist, when the hit is
 * activated or dragged (e.g. {@code musik:isrc:…}, or the regular YouTube link).
 */
public record SearchResult(EntityKind kind, String title, String subtitle, String uri, String source,
                           String artist, String release, String version, String isrc,
                           long durationMs, String playUri) {

    public SearchResult {
        title    = title    == null ? "" : title;
        subtitle = subtitle == null ? "" : subtitle;
        source   = source   == null ? "" : source;
        artist   = blankToNull(artist);
        release  = blankToNull(release);
        version  = blankToNull(version);
        isrc     = blankToNull(isrc);
        playUri  = blankToNull(playUri);
    }

    public SearchResult(EntityKind kind, String title, String subtitle, String uri, String source) {
        this(kind, title, subtitle, uri, source, null, null, null, null, 0, null);
    }

    /** A song-like hit with full metadata; {@code subtitle} is derived from artist/release. */
    public static SearchResult song(EntityKind kind, String title, String artist, String release,
                                    String version, String isrc, long durationMs,
                                    String uri, String playUri, String source) {
        String subtitle = artist != null && !artist.isBlank() ? artist : (release != null ? release : "");
        return new SearchResult(kind, title, subtitle, uri, source, artist, release, version, isrc,
            durationMs, playUri);
    }

    /** Whether this hit is a song-like entity eligible for cross-source grouping. */
    public boolean isSong() {
        return kind == EntityKind.RECORDING || kind == EntityKind.TRACK || kind == EntityKind.VIDEO;
    }

    // ── JSON (for the view cache) ────────────────────────────────────────────────

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("kind", kind.name());
        o.addProperty("title", title);
        o.addProperty("subtitle", subtitle);
        o.addProperty("uri", uri);
        o.addProperty("source", source);
        o.addProperty("artist", artist);
        o.addProperty("release", release);
        o.addProperty("version", version);
        o.addProperty("isrc", isrc);
        o.addProperty("durationMs", durationMs);
        o.addProperty("playUri", playUri);
        return o;
    }

    public static SearchResult fromJson(JsonObject o) {
        EntityKind k;
        try { k = EntityKind.valueOf(str(o, "kind")); } catch (Exception e) { k = EntityKind.OTHER; }
        long d = o.has("durationMs") && !o.get("durationMs").isJsonNull() ? o.get("durationMs").getAsLong() : 0;
        return new SearchResult(k, str(o, "title"), str(o, "subtitle"), str(o, "uri"), str(o, "source"),
            str(o, "artist"), str(o, "release"), str(o, "version"), str(o, "isrc"), d, str(o, "playUri"));
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
