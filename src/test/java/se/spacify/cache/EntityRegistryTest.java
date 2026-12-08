package se.spacify.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public class EntityRegistryTest {

    @Test public void registersAndDescribesByNormalisedUri() throws Exception {
        Path f = Files.createTempDirectory("entities").resolve("entities.json");
        EntityRegistry r = new EntityRegistry(f);
        r.registerTrack("musik:isrc:gb-aye-06-01498", "Something", "The Beatles", "Abbey Road", null, 182000, "MusicBrainz", "GBAYE0601498");
        EntityRegistry.Entity e = r.describe("musik:isrc:GBAYE0601498");
        assertNotNull(e);
        assertEquals("Something", e.title());
        assertEquals("Abbey Road", e.release());
        r.saveNow();
        EntityRegistry reloaded = new EntityRegistry(f);
        assertEquals("The Beatles", reloaded.find("musik:isrc:GBAYE0601498").artist());
    }

    @Test public void canonicalisesYouTubeLinks() throws Exception {
        EntityRegistry r = new EntityRegistry(Files.createTempDirectory("entities").resolve("e.json"));
        r.registerTrack("https://youtu.be/fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", null, null, 0, "YouTube", null);
        assertEquals("Queen", r.find("https://www.youtube.com/watch?v=fJ9rUzIMcZQ").artist());
    }

    @Test public void describesMusikNameFormWithoutRegistration() throws Exception {
        EntityRegistry r = new EntityRegistry(Files.createTempDirectory("entities").resolve("e.json"));
        EntityRegistry.Entity e = r.describe("musik:track?name=Yesterday&artist_name=The%20Beatles");
        assertNotNull(e);
        assertEquals("Yesterday", e.title());
        assertEquals("The Beatles", e.artist());
        assertNull(r.describe("https://example.com/x"));
    }

    @Test public void mergeKeepsExistingDetail() throws Exception {
        EntityRegistry r = new EntityRegistry(Files.createTempDirectory("entities").resolve("e.json"));
        r.registerTrack("musik:isrc:AAA111", "T", "A", null, null, 0, "MusicBrainz", null);
        r.registerTrack("musik:isrc:AAA111", "T", null, "Album", null, 1000, null, null);
        EntityRegistry.Entity e = r.find("musik:isrc:AAA111");
        assertEquals("A", e.artist());
        assertEquals("Album", e.release());
        assertEquals(1000, e.durationMs());
    }
}
