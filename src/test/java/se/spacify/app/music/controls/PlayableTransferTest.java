package se.spacify.app.music.controls;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.util.List;

import org.junit.Test;

import se.spacify.app.music.model.PlayableRef;

public class PlayableTransferTest {

    @Test public void transferableOffersUriTextAndRichRefs() throws Exception {
        var a = PlayableRef.track("https://www.youtube.com/watch?v=fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", 0);
        var b = PlayableRef.track("musik:isrc:GBAYE0601498", "Something", "The Beatles", 1000);
        var t = new PlayableTransfer.PlayableTransferable(List.of(a, b), false, null);
        assertTrue(t.isDataFlavorSupported(DataFlavor.stringFlavor));
        assertTrue(t.isDataFlavorSupported(PlayableTransfer.URI_LIST_FLAVOR));
        assertEquals("https://www.youtube.com/watch?v=fJ9rUzIMcZQ\nmusik:isrc:GBAYE0601498",
            t.getTransferData(DataFlavor.stringFlavor));
        assertEquals(2, PlayableTransfer.read(t).size());
        assertEquals("Queen", PlayableTransfer.read(t).get(0).getArtist());
    }

    @Test public void pastesUrisFromPlainText() {
        var refs = PlayableTransfer.read(new StringSelection(
            "# comment\nhttps://www.youtube.com/watch?v=fJ9rUzIMcZQ\nnot a uri\nmusik:isrc:GBAYE0601498\n"));
        assertEquals(2, refs.size());
        assertEquals("https://www.youtube.com/watch?v=fJ9rUzIMcZQ", refs.get(0).getPlayUri());
    }
}
