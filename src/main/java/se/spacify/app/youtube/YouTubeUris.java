package se.spacify.app.youtube;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conversions between a YouTube video id and the service-specific link that is
 * stored in playlists and dragged around: the regular
 * {@code https://www.youtube.com/watch?v=<id>} URL. The legacy
 * {@code spacify:youtube:<id>} form (and {@code youtu.be} / {@code music.youtube.com}
 * / {@code /shorts/} / {@code /embed/} links) are still understood so existing
 * playlists keep playing.
 */
public final class YouTubeUris {

    private YouTubeUris() {}

    public static final String LEGACY_PREFIX = "spacify:youtube:";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern PATH_ID =
        Pattern.compile("^/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{11})(?:[/?#].*)?$");

    /** The regular watch URL for a video id. */
    public static String watchUrl(String videoId) {
        return "https://www.youtube.com/watch?v=" + videoId;
    }

    /** True if {@code uri} names a YouTube video in any supported form. */
    public static boolean isYouTube(String uri) {
        return videoIdOf(uri) != null || (uri != null && uri.startsWith(LEGACY_PREFIX));
    }

    /**
     * The video id named by a YouTube link or legacy URI, or {@code null}. A legacy
     * {@code spacify:youtube:<query>} whose remainder isn't an id yields {@code null}
     * (it's a search query; see {@link #legacyQuery}).
     */
    public static String videoIdOf(String uri) {
        if (uri == null) return null;
        String s = uri.trim();
        if (s.startsWith(LEGACY_PREFIX)) {
            String rest = s.substring(LEGACY_PREFIX.length());
            return ID.matcher(rest).matches() ? rest : null;
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) return null;
        try {
            URI u = URI.create(s);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            if (host.startsWith("www.")) host = host.substring(4);
            if (host.equals("youtu.be")) {
                String p = u.getPath() == null ? "" : u.getPath();
                Matcher m = Pattern.compile("^/([A-Za-z0-9_-]{11})").matcher(p);
                return m.find() ? m.group(1) : null;
            }
            if (host.equals("youtube.com") || host.equals("m.youtube.com")
                    || host.equals("music.youtube.com") || host.equals("youtube-nocookie.com")) {
                String path = u.getPath() == null ? "" : u.getPath();
                if (path.equals("/watch")) {
                    String q = u.getRawQuery();
                    if (q == null) return null;
                    for (String pair : q.split("&")) {
                        if (pair.startsWith("v=")) {
                            String v = URLDecoder.decode(pair.substring(2), StandardCharsets.UTF_8);
                            return ID.matcher(v).matches() ? v : null;
                        }
                    }
                    return null;
                }
                Matcher m = PATH_ID.matcher(path);
                return m.matches() ? m.group(1) : null;
            }
        } catch (IllegalArgumentException ignored) {
            // malformed URL: not ours.
        }
        return null;
    }

    /** The search query of a legacy {@code spacify:youtube:<query>} URI, else null. */
    public static String legacyQuery(String uri) {
        if (uri == null || !uri.startsWith(LEGACY_PREFIX)) return null;
        String rest = uri.substring(LEGACY_PREFIX.length());
        return ID.matcher(rest).matches() ? null : rest;
    }

    /** The canonical form of a recognised YouTube URI (the watch URL), else {@code uri} unchanged. */
    public static String canonical(String uri) {
        String id = videoIdOf(uri);
        return id != null ? watchUrl(id) : uri;
    }
}
