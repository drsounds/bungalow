package se.spacify.app.youtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class YouTubeUrisTest {
    private static final String ID = "fJ9rUzIMcZQ";

    @Test public void understandsAllLinkForms() {
        assertEquals(ID, YouTubeUris.videoIdOf("https://www.youtube.com/watch?v=" + ID));
        assertEquals(ID, YouTubeUris.videoIdOf("https://www.youtube.com/watch?feature=share&v=" + ID + "&t=4"));
        assertEquals(ID, YouTubeUris.videoIdOf("https://youtu.be/" + ID + "?t=3"));
        assertEquals(ID, YouTubeUris.videoIdOf("https://music.youtube.com/watch?v=" + ID));
        assertEquals(ID, YouTubeUris.videoIdOf("https://www.youtube.com/shorts/" + ID));
        assertEquals(ID, YouTubeUris.videoIdOf("spacify:youtube:" + ID));
    }

    @Test public void rejectsOthers() {
        assertNull(YouTubeUris.videoIdOf("https://example.com/watch?v=" + ID));
        assertNull(YouTubeUris.videoIdOf("musik:isrc:GBAYE0601498"));
        assertNull(YouTubeUris.videoIdOf(null));
        assertFalse(YouTubeUris.isYouTube("https://vimeo.com/123"));
    }

    @Test public void canonicalisesToWatchUrl() {
        assertEquals("https://www.youtube.com/watch?v=" + ID, YouTubeUris.canonical("https://youtu.be/" + ID));
        assertEquals("some query", YouTubeUris.legacyQuery("spacify:youtube:some query"));
        assertTrue(YouTubeUris.isYouTube("spacify:youtube:some query"));
    }
}
