package se.spacify.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import com.google.gson.JsonObject;

public class JsonCacheTest {

    @Test public void persistsToJsonFilesAndReloads() throws Exception {
        Path dir = Files.createTempDirectory("jsoncache");
        JsonCache a = new JsonCache(dir);
        JsonObject o = new JsonObject();
        o.addProperty("x", 1);
        a.put("musicbrainz:release?query=abba", o);
        a.flush();
        try (var files = Files.list(dir)) {
            assertTrue(files.anyMatch(p -> p.toString().endsWith(".json")));
        }
        // A fresh instance (as after a restart) sees the previous result.
        JsonCache b = new JsonCache(dir);
        JsonCache.Entry e = b.get("musicbrainz:release?query=abba");
        assertNotNull(e);
        assertEquals(1, e.data().getAsJsonObject().get("x").getAsInt());
        assertNull(b.get("other"));
    }

    @Test public void cacheOnlyModeIsScopedToTheCall() {
        assertFalse(JsonCache.isCacheOnly());
        boolean inside = JsonCache.cacheOnly(JsonCache::isCacheOnly);
        assertTrue(inside);
        assertFalse(JsonCache.isCacheOnly());
    }
}
