package se.spacify.app.youtube;

import java.util.ArrayList;
import java.util.List;

import se.spacify.aspect.Aspect;
import se.spacify.aspect.AspectManager;
import se.spacify.cache.EntityRegistry;
import se.spacify.search.EntityKind;
import se.spacify.search.SongMatcher;
import se.spacify.search.SearchProvider;
import se.spacify.search.SearchResult;

/**
 * Contributes YouTube video matches to the unified search view. Each result
 * carries the regular YouTube watch link, which the search view plays on the
 * YouTube service. Uses the Data API key when configured (via the service).
 */
public final class YouTubeSearchProvider implements SearchProvider {

    private static final int LIMIT = 8;

    private final YouTubeMusicService service;

    public YouTubeSearchProvider(YouTubeMusicService service) {
        this.service = service;
    }

    @Override public String getId()   { return "search.youtube"; }
    @Override public String getName() { return "YouTube"; }
    @Override public void onRegister(AspectManager<? extends Aspect> manager) {}

    @Override
    public List<SearchResult> search(String query) {
        List<SearchResult> out = new ArrayList<>();
        for (YouTubeSearch.Result r : YouTubeSearch.search(query, service.apiKey())) {
            // The service-specific link — the regular YouTube URL — is both what a click
            // plays and what lands in a playlist when the hit is dragged there.
            String link = YouTubeUris.watchUrl(r.videoId());
            SongMatcher.Meta meta = SongMatcher.parse(r.title(), null, null);
            EntityRegistry.get().registerTrack(link, meta.title(), meta.artists().isEmpty() ? null : meta.artistLine(),
                null, meta.version().isEmpty() ? null : meta.version(), 0, getName(), null);
            out.add(new SearchResult(EntityKind.VIDEO, r.title(), getName(), link, getName(),
                null, null, null, null, 0, link));
            if (out.size() >= LIMIT) break;
        }
        return out;
    }
}
