package se.spacify.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import se.spacify.search.SongMatcher.Meta;
import se.spacify.search.SongMatcher.SongGroup;

public class SongMatcherTest {

    private static SearchResult rec(String title, String artist, String release, String isrc, String source) {
        String uri = isrc != null ? "musik:isrc:" + isrc : "musik:track?name=" + title;
        return SearchResult.song(EntityKind.RECORDING, title, artist, release, null, isrc, 0, uri, uri, source);
    }

    private static SearchResult video(String title, String id) {
        String link = "https://www.youtube.com/watch?v=" + id;
        return new SearchResult(EntityKind.VIDEO, title, "YouTube", link, "YouTube", null, null, null, null, 0, link);
    }

    @Test public void parsesVideoTitleIntoArtistTitleAndNoise() {
        Meta m = SongMatcher.parse("Queen - Bohemian Rhapsody (Official Video Remastered)", null, null);
        assertEquals("Bohemian Rhapsody", m.title());
        assertEquals(List.of("Queen"), m.artists());
        assertEquals("Official Video Remastered", m.version());   // "remastered" marks a version
    }

    @Test public void stripsOfficialVideoNoise() {
        Meta m = SongMatcher.parse("Queen - Bohemian Rhapsody (Official Video)", null, null);
        assertEquals("Bohemian Rhapsody", m.title());
        assertEquals("", m.version());
    }

    @Test public void liftsVersionAndFeaturing() {
        Meta m = SongMatcher.parse("Song Name (feat. Other Guy) - Remastered 2011", "Main Artist", null);
        assertEquals("Song Name", m.title());
        assertEquals("Remastered 2011", m.version());
        assertEquals(List.of("Main Artist", "Other Guy"), m.artists());
    }

    @Test public void keepsNonVersionBrackets() {
        Meta m = SongMatcher.parse("(I Can't Get No) Satisfaction", "The Rolling Stones", null);
        assertEquals("(I Can't Get No) Satisfaction", m.title());
    }

    @Test public void groupsByIdentifierFirst() {
        List<SongGroup> g = SongMatcher.group(List.of(
            rec("Something", "The Beatles", "Abbey Road", "GBAYE0601498", "MusicBrainz"),
            rec("Something - 2019 Mix", "Beatles", null, "GBAYE0601498", "Library")));
        assertEquals(1, g.size());
        assertEquals(2, g.get(0).hits().size());
        assertEquals("musik:isrc:GBAYE0601498", g.get(0).playUri());
    }

    @Test public void groupsByMetadataAcrossSources() {
        List<SongGroup> g = SongMatcher.group(List.of(
            rec("Bohemian Rhapsody", "Queen", "A Night at the Opera", "GBUM71029604", "MusicBrainz"),
            video("Queen - Bohemian Rhapsody (Official Video)", "fJ9rUzIMcZQ"),
            video("Queen - Bohemian Rhapsody - Live at Wembley", "abcdefghijk"),
            video("Some Other Band - Intro", "zzzzzzzzzzz")));
        assertEquals(2, g.size());
        SongGroup queen = g.get(0);
        assertEquals(3, queen.hits().size());
        assertEquals("Bohemian Rhapsody", queen.title());
        assertEquals("Queen", queen.artist());
        assertEquals("A Night at the Opera", queen.release());
        // ISRC known by one source → portable URI for the whole entry.
        assertEquals("musik:isrc:GBUM71029604", queen.playUri());
    }

    @Test public void doesNotMergeSameTitleDifferentArtists() {
        List<SongGroup> g = SongMatcher.group(List.of(
            rec("Intro", "Artist A", null, null, "MusicBrainz"),
            rec("Intro", "Artist B", null, null, "Library")));
        assertEquals(2, g.size());
    }

    @Test public void videoWithoutArtistDoesNotMergeOnTitleAlone() {
        List<SongGroup> g = SongMatcher.group(List.of(
            rec("Intro", "Artist A", null, null, "MusicBrainz"),
            video("Intro", "aaaaaaaaaaa")));
        assertEquals(2, g.size());
    }

    @Test public void dedupesIdenticalHits() {
        SearchResult a = video("Queen - Bohemian Rhapsody", "fJ9rUzIMcZQ");
        List<SongGroup> g = SongMatcher.group(List.of(a, a));
        assertEquals(1, g.size());
        assertEquals(1, g.get(0).hits().size());
    }

    @Test public void youtubeOnlyGroupPlaysItsLink() {
        List<SongGroup> g = SongMatcher.group(List.of(
            video("Queen - Bohemian Rhapsody (Official Video)", "fJ9rUzIMcZQ"),
            video("Queen - Bohemian Rhapsody (Lyrics)", "bbbbbbbbbbb")));
        assertEquals(1, g.size());
        assertTrue(g.get(0).playUri().startsWith("https://www.youtube.com/watch?v="));
    }

    @Test public void normalisesAccentsAndThe() {
        assertEquals(SongMatcher.norm("The Beyoncé"), SongMatcher.norm("beyonce"));
    }
}
