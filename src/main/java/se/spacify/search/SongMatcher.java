package se.spacify.search;

import se.spacify.app.music.net.MusikUri;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the same song found on several services into one {@link SongGroup},
 * the way early Spotify matched a playlist entry to whatever could play it:
 * <ol>
 *   <li><b>by identifier</b> — hits sharing an ISRC are the same recording, whatever
 *       their titles look like;</li>
 *   <li><b>then by metadata</b> — otherwise hits whose normalised <em>title</em>
 *       and <em>artists</em> agree are merged. The title is parsed first: noise like
 *       "(Official Video)" is dropped, "feat. X" is moved to the artists, and version
 *       markers ("Remastered 2011", "Live", "Radio Edit") are split off into a
 *       separate {@link Meta#version() version}, so a remaster and the original (or a
 *       YouTube upload titled {@code "Artist - Title (Official Video)"}) land in one
 *       entry and the differing versions are listed beneath it.</li>
 * </ol>
 * Matching is deliberately conservative: a metadata match needs overlapping artists
 * on both sides, so two unrelated songs both called "Intro" are never fused.
 */
public final class SongMatcher {

    private SongMatcher() {}

    /** Parsed, comparable metadata of one hit. {@code artists} are display names. */
    public record Meta(String title, String version, List<String> artists) {
        /** Normalised title (the grouping key component). */
        public String titleKey() { return norm(title); }
        public List<String> artistKeys() {
            List<String> out = new ArrayList<>();
            for (String a : artists) { String n = norm(a); if (!n.isEmpty() && !out.contains(n)) out.add(n); }
            return out;
        }
        public String artistLine() { return String.join(", ", artists); }
    }

    /** A search hit together with its parsed metadata. */
    public record Hit(SearchResult result, Meta meta) {}

    /** One song and every hit that resolved to it, in arrival order. */
    public static final class SongGroup {
        private final List<Hit> hits = new ArrayList<>();

        public List<Hit> hits() { return hits; }
        public boolean isMulti() { return hits.size() > 1; }

        /** The hit whose metadata represents the group: one with an ISRC, else a non-video, else the first. */
        public Hit primary() {
            Hit best = hits.get(0);
            int bestScore = score(best);
            for (Hit h : hits) { int s = score(h); if (s > bestScore) { best = h; bestScore = s; } }
            return best;
        }

        private static int score(Hit h) {
            int s = 0;
            if (h.result().isrc() != null) s += 4;
            if (h.result().kind() != EntityKind.VIDEO) s += 2;
            if (h.result().release() != null) s += 1;
            return s;
        }

        public String title()  { return primary().meta().title(); }
        public String artist() {
            Hit p = primary();
            if (p.result().artist() != null) return p.result().artist();
            if (!p.meta().artists().isEmpty()) return p.meta().artistLine();
            for (Hit h : hits) if (!h.meta().artists().isEmpty()) return h.meta().artistLine();
            return "";
        }
        public String release() {
            for (Hit h : hits) if (h.result().release() != null) return h.result().release();
            return null;
        }
        public long durationMs() {
            for (Hit h : hits) if (h.result().durationMs() > 0) return h.result().durationMs();
            return 0;
        }
        /** The ISRC any hit carries, or null. */
        public String isrc() {
            for (Hit h : hits) if (h.result().isrc() != null) return h.result().isrc();
            return null;
        }

        /**
         * What to put in a playlist for the whole entry: the portable
         * {@code musik:isrc:} when any source knows the ISRC (it then resolves across
         * services), else the first hit's own playable URI (e.g. its YouTube link).
         */
        public String playUri() {
            String isrc = isrc();
            if (isrc != null) return MusikUri.isrc(isrc).toString();
            for (Hit h : hits) if (h.result().playUri() != null) return h.result().playUri();
            return null;
        }

        /** Stable identity for remembering expansion state across re-renders. */
        public String key() {
            String isrc = isrc();
            if (isrc != null) return "isrc:" + isrc;
            Meta m = primary().meta();
            return "meta:" + m.titleKey() + "|" + String.join("+", m.artistKeys());
        }
    }

    // ── Grouping ────────────────────────────────────────────────────────────────

    /**
     * Partition {@code results} (song-like hits only) into groups, preserving the
     * order in which each group first appeared. Identical hits (same source and
     * play URI) are collapsed.
     */
    public static List<SongGroup> group(List<SearchResult> results) {
        List<Hit> hits = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (SearchResult r : results) {
            if (!r.isSong()) continue;
            String ident = r.source() + "\u0000" + (r.playUri() != null ? r.playUri() : r.uri() + "|" + r.title());
            if (!seen.add(ident)) continue;
            hits.add(new Hit(r, parse(r)));
        }
        int n = hits.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;

        // Pass 1 — identifiers.
        for (int i = 0; i < n; i++) {
            String a = hits.get(i).result().isrc();
            if (a == null) continue;
            for (int j = i + 1; j < n; j++) {
                String b = hits.get(j).result().isrc();
                if (b != null && a.equalsIgnoreCase(b)) union(parent, i, j);
            }
        }
        // Pass 2 — metadata.
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (find(parent, i) == find(parent, j)) continue;
                if (sameSong(hits.get(i).meta(), hits.get(j).meta())) union(parent, i, j);
            }
        }

        List<SongGroup> groups = new ArrayList<>();
        int[] groupOf = new int[n];
        java.util.Arrays.fill(groupOf, -1);
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            if (groupOf[root] < 0) { groupOf[root] = groups.size(); groups.add(new SongGroup()); }
            groups.get(groupOf[root]).hits().add(hits.get(i));
        }
        return groups;
    }

    private static int find(int[] p, int x) {
        while (p[x] != x) { p[x] = p[p[x]]; x = p[x]; }
        return x;
    }

    private static void union(int[] p, int a, int b) {
        int ra = find(p, a), rb = find(p, b);
        if (ra != rb) p[rb] = ra;
    }

    /** Same song by metadata: equal normalised title and overlapping artists. */
    static boolean sameSong(Meta a, Meta b) {
        String ta = a.titleKey(), tb = b.titleKey();
        if (ta.isEmpty() || !ta.equals(tb)) return false;
        List<String> aa = a.artistKeys(), ab = b.artistKeys();
        if (aa.isEmpty() || ab.isEmpty()) return false;
        for (String x : aa) for (String y : ab) if (x.equals(y)) return true;
        // "Beyoncé" vs "Beyoncé Knowles": one primary artist contains the other.
        String pa = aa.get(0), pb = ab.get(0);
        return pa.contains(pb) || pb.contains(pa);
    }

    // ── Metadata parsing ────────────────────────────────────────────────────────

    private static final Pattern BRACKETS = Pattern.compile("\\(([^()]*)\\)|\\[([^\\[\\]]*)\\]");
    private static final Pattern DASH = Pattern.compile("\\s+[-\u2013\u2014]\\s+");
    private static final Pattern FEAT = Pattern.compile("(?i)\\b(?:feat\\.?|ft\\.?|featuring)\\s+");
    private static final Pattern NOISE = Pattern.compile(
        "(?i)^(?:official\\s*)?(?:music\\s*|lyric\\s*|lyrics\\s*|audio\\s*|hd\\s*|hq\\s*|4k\\s*|full\\s*)*"
        + "(?:video|videoclip|audio|lyrics?|visuali[sz]er|song|clip|mv|hd|hq|4k|premiere)(?:\\s+(?:video|clip))?$"
        + "|^(?:video\\s+oficial|with\\s+lyrics?|lyrics?\\s+video|official|explicit|clean|hd|hq|4k)$");
    private static final Pattern VERSION = Pattern.compile(
        "(?i).*\\b(?:live|remix|mix|edit|remaster(?:ed)?|acoustic|demo|instrumental|version|mono|stereo|radio|"
        + "extended|session|cover|karaoke|reprise|deluxe|bonus|rework|unplugged|dub|original|single|album|"
        + "re-?recorded|anniversary)\\b.*|.*\\b(?:19|20)\\d{2}\\b.*");
    private static final Pattern ARTIST_SPLIT = Pattern.compile(
        "(?i)\\s*(?:,|;|&|\\band\\b|\\bx\\b|\\bwith\\b|\\bfeat\\.?|\\bft\\.?|\\bfeaturing\\b|\\bvs\\.?)\\s*");

    /** Parse a hit's metadata. Uses its explicit artist/version when set, else mines the title. */
    public static Meta parse(SearchResult r) {
        return parse(r.title(), r.artist() != null ? r.artist()
            : (r.kind() == EntityKind.RECORDING || r.kind() == EntityKind.TRACK ? r.subtitle() : null),
            r.version());
    }

    /** Parse a raw title (and optional artist/version) into comparable {@link Meta}. */
    public static Meta parse(String rawTitle, String rawArtist, String rawVersion) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        List<String> artists = new ArrayList<>();
        List<String> versions = new ArrayList<>();
        if (rawVersion != null && !rawVersion.isBlank()) versions.add(rawVersion.trim());

        String artist = rawArtist == null ? "" : rawArtist.trim();
        artist = artist.replaceAll("(?i)\\s*-\\s*topic$", "").replaceAll("(?i)VEVO$", "").trim();

        // "Artist - Title" (typical of video titles) when no artist was supplied.
        if (artist.isEmpty()) {
            Matcher d = DASH.matcher(title);
            if (d.find()) {
                String head = title.substring(0, d.start()).trim();
                String tail = title.substring(d.end()).trim();
                if (!head.isEmpty() && !tail.isEmpty()) { artist = head; title = tail; }
            }
        }

        // Bracketed groups: drop noise, lift features and versions, keep the rest.
        Matcher m = BRACKETS.matcher(title);
        StringBuilder kept = new StringBuilder();
        while (m.find()) {
            String inner = (m.group(1) != null ? m.group(1) : m.group(2)).trim();
            String repl;
            if (inner.isEmpty() || NOISE.matcher(inner).matches()) repl = "";
            else if (FEAT.matcher(inner).find()) { addArtists(artists, FEAT.matcher(inner).replaceFirst("")); repl = ""; }
            else if (VERSION.matcher(inner).matches()) { versions.add(inner); repl = ""; }
            else repl = m.group();
            m.appendReplacement(kept, Matcher.quoteReplacement(repl));
        }
        m.appendTail(kept);
        title = kept.toString().replaceAll("\\s{2,}", " ").trim();

        // Unbracketed "feat. X" in the title.
        Matcher f = FEAT.matcher(title);
        if (f.find()) {
            addArtists(artists, title.substring(f.end()));
            title = title.substring(0, f.start()).trim();
        }

        // Trailing " - Remastered 2011" / " - Live at …" style version suffix.
        Matcher d = DASH.matcher(title);
        int last = -1, lastEnd = -1;
        while (d.find()) { last = d.start(); lastEnd = d.end(); }
        if (last > 0) {
            String tail = title.substring(lastEnd).trim();
            if (VERSION.matcher(tail).matches()) {
                versions.add(tail);
                title = title.substring(0, last).trim();
            }
        }
        title = title.replaceAll("^[\"'\u201c\u201d]+|[\"'\u201c\u201d]+$", "").trim();

        List<String> all = new ArrayList<>();
        addArtists(all, artist);
        for (String a : artists) if (!all.contains(a)) all.add(a);
        return new Meta(title, String.join(", ", versions), all);
    }

    private static void addArtists(List<String> into, String raw) {
        if (raw == null) return;
        for (String part : ARTIST_SPLIT.split(raw)) {
            String p = part.trim();
            if (!p.isEmpty() && !into.contains(p)) into.add(p);
        }
    }

    /** Lower-case, accent-free, punctuation-free form used for comparison. */
    public static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        n = n.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (n.startsWith("the ")) n = n.substring(4);
        return n;
    }
}
