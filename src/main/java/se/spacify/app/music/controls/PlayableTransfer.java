package se.spacify.app.music.controls;

import se.spacify.app.music.model.PlayableKind;
import se.spacify.app.music.model.PlayableRef;
import se.spacify.cache.EntityRegistry;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Swing data transfer for playable entries, at URI level. One
 * {@link PlayableTransferable} offers the same selection in several flavors so it
 * moves between lists (drag-and-drop), within the clipboard (cut / copy / paste),
 * and to and from other applications:
 * <ul>
 *   <li>{@link #REFS_FLAVOR} — the rich in-JVM payload (title, artist, duration, …);</li>
 *   <li>{@link MusicTable#PLAYABLE_REF_FLAVOR} — the first entry, for sidebar playlist drops;</li>
 *   <li>{@code text/uri-list} and plain text — one URI per line (a regular YouTube
 *       link, a {@code musik:} URI, …), so entries can be pasted into a text field or
 *       a browser, and URIs copied there can be pasted straight into a playlist.</li>
 * </ul>
 */
public final class PlayableTransfer {

    private PlayableTransfer() {}

    /** In-JVM list of {@link PlayableRef}s. */
    public static final DataFlavor REFS_FLAVOR = newFlavor(
        DataFlavor.javaJVMLocalObjectMimeType + ";class=java.util.List");

    /** In-JVM row index, set when the source table can reorder itself. */
    public static final DataFlavor ROW_INDEX_FLAVOR = new DataFlavor(Integer.class, "application/x-spacify-row-index");

    /** {@code text/uri-list} as a String (RFC 2483: one URI per line, {@code #} comments). */
    public static final DataFlavor URI_LIST_FLAVOR = newFlavor("text/uri-list;class=java.lang.String");

    private static DataFlavor newFlavor(String mime) {
        try {
            return new DataFlavor(mime);
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // ── Transferable ────────────────────────────────────────────────────────────

    /** A selection of entries plus, optionally, the source row index for reordering. */
    public static final class PlayableTransferable implements Transferable {
        private final List<PlayableRef> refs;
        private final boolean expand;
        private final Integer rowIndex;

        public PlayableTransferable(List<PlayableRef> refs, boolean expand, Integer rowIndex) {
            this.refs = refs == null ? List.of() : List.copyOf(refs);
            this.expand = expand;
            this.rowIndex = rowIndex;
        }

        public List<PlayableRef> refs() { return refs; }

        @Override public DataFlavor[] getTransferDataFlavors() {
            List<DataFlavor> f = new ArrayList<>(6);
            if (!refs.isEmpty()) {
                f.add(REFS_FLAVOR);
                f.add(MusicTable.PLAYABLE_REF_FLAVOR);
                f.add(URI_LIST_FLAVOR);
                f.add(DataFlavor.stringFlavor);
            }
            if (rowIndex != null) f.add(ROW_INDEX_FLAVOR);
            return f.toArray(new DataFlavor[0]);
        }

        @Override public boolean isDataFlavorSupported(DataFlavor flavor) {
            for (DataFlavor f : getTransferDataFlavors()) if (f.equals(flavor)) return true;
            return false;
        }

        @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) throw new UnsupportedFlavorException(flavor);
            if (REFS_FLAVOR.equals(flavor)) return refs;
            if (MusicTable.PLAYABLE_REF_FLAVOR.equals(flavor)) return new MusicTable.PlaylistDrag(refs.get(0), expand);
            if (ROW_INDEX_FLAVOR.equals(flavor)) return rowIndex;
            return toText(refs);   // uri-list and plain text
        }
    }

    // ── Text form ───────────────────────────────────────────────────────────────

    /** The URIs of {@code refs}, one per line. */
    public static String toText(List<PlayableRef> refs) {
        StringBuilder sb = new StringBuilder();
        for (PlayableRef r : refs) {
            if (r.getPlayUri() == null || r.getPlayUri().isBlank()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(r.getPlayUri());
        }
        return sb.toString();
    }

    private static final Pattern URI_LINE = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:\\S.*$");

    /** The URIs found in {@code text}: one per line, {@code #} comments and non-URI lines ignored. */
    public static List<String> parseUris(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\\R")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (URI_LINE.matcher(s).matches() && !out.contains(s)) out.add(s);
        }
        return out;
    }

    // ── Reading a transferable ──────────────────────────────────────────────────

    /** True if {@code t} carries something that can be turned into playlist entries. */
    public static boolean canRead(Transferable t) {
        if (t == null) return false;
        return t.isDataFlavorSupported(REFS_FLAVOR)
            || t.isDataFlavorSupported(MusicTable.PLAYABLE_REF_FLAVOR)
            || t.isDataFlavorSupported(URI_LIST_FLAVOR)
            || t.isDataFlavorSupported(DataFlavor.stringFlavor);
    }

    /**
     * The entries in {@code t}: the rich ref list when it came from one of our lists,
     * else each URI found in the text — described from the {@link EntityRegistry}
     * where known (and looked up in the background otherwise) so it carries its
     * title/artist rather than just the URI.
     */
    @SuppressWarnings("unchecked")
    public static List<PlayableRef> read(Transferable t) {
        List<PlayableRef> out = new ArrayList<>();
        if (t == null) return out;
        try {
            if (t.isDataFlavorSupported(REFS_FLAVOR)) {
                for (Object o : (List<Object>) t.getTransferData(REFS_FLAVOR)) {
                    if (o instanceof PlayableRef r) out.add(r);
                }
                if (!out.isEmpty()) return out;
            }
            if (t.isDataFlavorSupported(MusicTable.PLAYABLE_REF_FLAVOR)) {
                MusicTable.PlaylistDrag d = (MusicTable.PlaylistDrag) t.getTransferData(MusicTable.PLAYABLE_REF_FLAVOR);
                if (d != null && d.ref() != null) return new ArrayList<>(List.of(d.ref()));
            }
            String text = null;
            if (t.isDataFlavorSupported(URI_LIST_FLAVOR)) text = (String) t.getTransferData(URI_LIST_FLAVOR);
            else if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) text = (String) t.getTransferData(DataFlavor.stringFlavor);
            for (String uri : parseUris(text)) out.add(refForUri(uri));
        } catch (Exception ignored) {
            // an unreadable clipboard simply pastes nothing.
        }
        return out;
    }

    /** A playlist entry for a bare URI, filled in from the entity registry. */
    public static PlayableRef refForUri(String uri) {
        EntityRegistry reg = EntityRegistry.get();
        EntityRegistry.Entity e = reg.describe(uri);
        reg.resolveAsync(uri);   // fetch + cache the full details if we don't have them yet
        String title = e != null && e.title() != null && !e.title().isBlank() ? e.title() : uri;
        return new PlayableRef(PlayableKind.fromUri(uri), uri, title,
            e != null ? e.artist() : null, e != null ? e.durationMs() : 0, List.of());
    }
}
