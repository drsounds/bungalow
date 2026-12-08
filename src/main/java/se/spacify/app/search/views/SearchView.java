package se.spacify.app.search.views;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import se.spacify.app.music.controls.PlayableTransfer;
import se.spacify.app.music.model.PlayableKind;
import se.spacify.app.music.model.PlayableRef;
import se.spacify.app.youtube.YouTubeUris;
import se.spacify.cache.JsonCache;
import se.spacify.navigation.View;
import se.spacify.navigation.ViewStack;
import se.spacify.search.EntityKind;
import se.spacify.search.SearchProvider;
import se.spacify.search.SearchResult;
import se.spacify.search.SongMatcher;
import se.spacify.search.SongMatcher.Hit;
import se.spacify.search.SongMatcher.SongGroup;
import se.spacify.service.media.PlayRequest;
import se.spacify.service.media.PlaybackCoordinator;
import se.spacify.ui.theme.ThemeManager;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The unified search screen ({@code spacify:search?q=…}). It queries every
 * registered {@link SearchProvider} off the EDT — streaming each provider's
 * results in as they arrive — and presents them grouped into sections by
 * {@link EntityKind}.
 *
 * <p>Songs found on several services (library, MusicBrainz, YouTube, …) are resolved
 * into one entry by {@link SongMatcher} — by identifier first, then by parsed
 * artist / title / version metadata. A merged entry is expandable: its arrow reveals a
 * darker, rounded, bordered area listing every resolved version with the source that
 * has it. Song entries and versions can be dragged into a playlist (carrying the
 * portable {@code musik:isrc:} URI, or the source's own link such as the regular
 * YouTube URL) and played by click.
 *
 * <p>Results are cached (see {@link JsonCache}) per query: re-running a query shows
 * its previous result instantly while the fresh one loads, then swaps it in.
 */
public class SearchView extends View {

    private static final Icon ICON_COLLAPSED = loadIcon("/images/ic_expand.png");
    private static final Icon ICON_EXPANDED  = loadIcon("/images/ic_expanded.png");

    private final JLabel queryLabel;
    private final JPanel resultsPanel;
    private final List<SearchResult> all = new ArrayList<>();
    /** Keys of merged song entries the user has expanded; survives re-renders. */
    private final Set<String> expanded = new HashSet<>();

    private SwingWorker<Void, List<SearchResult>> worker;
    private int seq;

    public SearchView(ViewStack viewStack) {
        super(viewStack);
        getComponent().setLayout(new BorderLayout(0, 12));
        getComponent().setOpaque(false);
        getComponent().setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));

        queryLabel = new JLabel("Search");
        queryLabel.setFont(queryLabel.getFont().deriveFont(Font.BOLD, 20f));
        queryLabel.setForeground(Color.WHITE);
        getComponent().add(queryLabel, BorderLayout.NORTH);

        resultsPanel = new JPanel();
        resultsPanel.setLayout(new BoxLayout(resultsPanel, BoxLayout.Y_AXIS));
        resultsPanel.setOpaque(false);

        JScrollPane scroll = new JScrollPane(resultsPanel);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        getComponent().add(scroll, BorderLayout.CENTER);
    }

    @Override
    public boolean acceptsUri(String uri) {
        return uri != null && uri.matches("spacify:search.*");
    }

    @Override
    public void navigate(String uri) {
        String query = "";
        if (uri.contains("?q=")) {
            query = URLDecoder.decode(uri.substring(uri.indexOf("?q=") + 3), StandardCharsets.UTF_8);
        }
        final String title = query.isEmpty() ? "Search" : "Results for: " + query;
        queryLabel.setText(title);

        // Supersede any in-flight search.
        final int mySeq = ++seq;
        if (worker != null) worker.cancel(true);
        all.clear();
        expanded.clear();

        // Stale-while-revalidate: paint this query's previous result at once.
        final String cacheKey = "search:" + query.trim().toLowerCase();
        boolean stale = false;
        if (!query.isBlank()) {
            all.addAll(readCached(cacheKey));
            stale = !all.isEmpty();
        }
        final boolean showingStale = stale;
        if (showingStale) queryLabel.setText(title + " — refreshing…");
        render();

        if (query.isBlank()) return;

        List<SearchProvider> providers = new ArrayList<>(getMainWindow().getSearchManager().providers());
        final String q = query;
        final List<SearchResult> fresh = new ArrayList<>();
        final AtomicBoolean failed = new AtomicBoolean(false);
        worker = new SwingWorker<>() {
            @Override protected Void doInBackground() {
                for (SearchProvider p : providers) {
                    if (isCancelled()) break;
                    try {
                        List<SearchResult> rs = p.search(q);
                        if (rs != null && !rs.isEmpty()) publish(rs);
                    } catch (Exception ignored) {
                        failed.set(true);   // one provider failing is fine
                    }
                }
                return null;
            }
            @Override protected void process(List<List<SearchResult>> chunks) {
                if (mySeq != seq) return;   // a newer search started
                for (List<SearchResult> rs : chunks) {
                    fresh.addAll(rs);
                    // Without a stale result on screen, stream hits in as they arrive;
                    // with one, hold the swap until every provider has answered.
                    if (!showingStale) all.addAll(rs);
                }
                if (!showingStale) render();
            }
            @Override protected void done() {
                if (mySeq != seq || isCancelled()) return;
                queryLabel.setText(title);
                if (showingStale && (!fresh.isEmpty() || !failed.get())) {
                    all.clear();
                    all.addAll(fresh);
                    render();
                }
                if (!fresh.isEmpty()) writeCached(cacheKey, fresh);
            }
        };
        worker.execute();
    }

    // ── Result cache ────────────────────────────────────────────────────────────

    private static List<SearchResult> readCached(String key) {
        List<SearchResult> out = new ArrayList<>();
        try {
            JsonElement data = JsonCache.get().data(key);
            if (data != null && data.isJsonArray()) {
                for (JsonElement e : data.getAsJsonArray()) {
                    if (e.isJsonObject()) out.add(SearchResult.fromJson(e.getAsJsonObject()));
                }
            }
        } catch (RuntimeException ignored) {
            out.clear();   // a corrupt entry is just a miss
        }
        return out;
    }

    private static void writeCached(String key, List<SearchResult> results) {
        JsonArray arr = new JsonArray();
        for (SearchResult r : results) arr.add(r.toJson());
        JsonCache.get().put(key, arr);
    }

    // ── Rendering ───────────────────────────────────────────────────────────────

    /** Rebuild the grouped sections from {@link #all}. */
    private void render() {
        resultsPanel.removeAll();

        // Sections by kind order; the song-like kinds share one "Songs" section whose
        // hits are first merged across sources.
        List<SongGroup> songs = SongMatcher.group(all);
        TreeMap<Integer, String> sections = new TreeMap<>();
        for (SearchResult r : all) if (!r.isSong()) sections.put(r.kind().order(), r.kind().label());
        if (!songs.isEmpty()) sections.put(EntityKind.RECORDING.order(), "Songs");

        for (var section : sections.entrySet()) {
            resultsPanel.add(sectionHeader(section.getValue()));
            if (section.getKey() == EntityKind.RECORDING.order() && !songs.isEmpty()) {
                for (SongGroup g : songs) resultsPanel.add(g.isMulti() ? groupEntry(g) : resultRow(g.hits().get(0).result()));
            } else {
                for (SearchResult r : all) {
                    if (!r.isSong() && r.kind().order() == section.getKey()) resultsPanel.add(resultRow(r));
                }
            }
        }
        if (all.isEmpty()) {
            JLabel none = new JLabel("No results");
            none.setForeground(new Color(150, 150, 150));
            none.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
            resultsPanel.add(none);
        }
        resultsPanel.revalidate();
        resultsPanel.repaint();
    }

    private static JLabel sectionHeader(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 14f));
        l.setForeground(new Color(180, 180, 180));
        l.setBorder(BorderFactory.createEmptyBorder(12, 0, 4, 0));
        l.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
        return l;
    }

    /** A plain result: one hit, one line. */
    private JComponent resultRow(SearchResult r) {
        String text = "<html>" + escape(r.title())
            + (r.subtitle().isEmpty() ? "" : " <font color='#999999'>— " + escape(r.subtitle()) + "</font>")
            + (r.source().isEmpty() ? "" : "  <font color='#777777'>[" + escape(r.source()) + "]</font>")
            + "</html>";
        JLabel row = new JLabel(text);
        row.setForeground(new Color(220, 220, 220));
        row.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
        row.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height + 10));
        if (isActivatable(r)) {
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            row.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { activate(r); }
                @Override public void mouseEntered(MouseEvent e) { row.setForeground(ThemeManager.getAccentBackgroundColor()); }
                @Override public void mouseExited(MouseEvent e)  { row.setForeground(new Color(220, 220, 220)); }
            });
        }
        if (r.isSong() && r.playUri() != null) installDrag(row, () -> List.of(refFor(r)));
        return row;
    }

    // ── Merged song entry ───────────────────────────────────────────────────────

    /** An expandable entry for one song resolved from several sources. */
    private JComponent groupEntry(SongGroup g) {
        final String key = g.key();
        final boolean open = expanded.contains(key);

        JPanel entry = new JPanel();
        entry.setLayout(new BoxLayout(entry, BoxLayout.Y_AXIS));
        entry.setOpaque(false);
        entry.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);

        // Header: arrow · "Title — Artist" · "N versions".
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
        header.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);

        JLabel arrow = new JLabel(open ? ICON_EXPANDED : ICON_COLLAPSED);
        if (ICON_EXPANDED == null || ICON_COLLAPSED == null) arrow.setText(open ? "▾" : "▸");
        arrow.setForeground(new Color(200, 200, 200));
        header.add(arrow, BorderLayout.WEST);

        String artist = g.artist();
        String sources = sourceSummary(g);
        JLabel text = new JLabel("<html>" + escape(g.title())
            + (artist.isEmpty() ? "" : " <font color='#999999'>— " + escape(artist) + "</font>")
            + (g.release() == null ? "" : " <font color='#777777'>· " + escape(g.release()) + "</font>")
            + "</html>");
        text.setForeground(new Color(220, 220, 220));
        header.add(text, BorderLayout.CENTER);

        JLabel count = new JLabel(g.hits().size() + " versions · " + sources);
        count.setForeground(new Color(119, 119, 119));
        header.add(count, BorderLayout.EAST);

        header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        header.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() >= 2) { playGroup(g); return; }
                if (!expanded.remove(key)) expanded.add(key);
                render();
            }
            @Override public void mouseEntered(MouseEvent e) { text.setForeground(ThemeManager.getAccentBackgroundColor()); }
            @Override public void mouseExited(MouseEvent e)  { text.setForeground(new Color(220, 220, 220)); }
        });
        if (g.playUri() != null) installDrag(header, () -> List.of(refFor(g)));
        header.setMaximumSize(new Dimension(Integer.MAX_VALUE, header.getPreferredSize().height));
        entry.add(header);

        if (open) {
            RoundedPanel area = new RoundedPanel();
            area.setLayout(new BoxLayout(area, BoxLayout.Y_AXIS));
            area.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            area.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            for (Hit h : g.hits()) area.add(versionRow(h));
            JPanel indent = new JPanel(new BorderLayout());
            indent.setOpaque(false);
            indent.setBorder(BorderFactory.createEmptyBorder(0, 30, 6, 0));
            indent.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            indent.add(area, BorderLayout.CENTER);
            indent.setMaximumSize(new Dimension(Integer.MAX_VALUE, indent.getPreferredSize().height));
            entry.add(indent);
        }
        entry.setMaximumSize(new Dimension(Integer.MAX_VALUE, entry.getPreferredSize().height));
        return entry;
    }

    /** One resolved version inside the expanded area: source badge · version/title · release · length. */
    private JComponent versionRow(Hit h) {
        SearchResult r = h.result();
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
        row.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);

        JLabel badge = new SourceBadge(r.source());
        row.add(badge, BorderLayout.WEST);

        String version = h.meta().version();
        String label = version.isEmpty() ? "Original / unspecified version" : version;
        // A video keeps its full upload title so the user can tell uploads apart.
        String detail = r.kind() == EntityKind.VIDEO ? r.title() : (r.release() != null ? r.release() : "");
        JLabel text = new JLabel("<html>" + escape(label)
            + (detail.isEmpty() ? "" : " <font color='#888888'>— " + escape(detail) + "</font>") + "</html>");
        text.setForeground(new Color(214, 214, 214));
        row.add(text, BorderLayout.CENTER);

        if (r.durationMs() > 0) {
            JLabel dur = new JLabel(se.spacify.app.music.controls.MusicTable.fmtDuration(r.durationMs()));
            dur.setForeground(new Color(140, 140, 140));
            row.add(dur, BorderLayout.EAST);
        }

        if (isActivatable(r)) {
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            row.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { activate(r); }
                @Override public void mouseEntered(MouseEvent e) { text.setForeground(ThemeManager.getAccentBackgroundColor()); }
                @Override public void mouseExited(MouseEvent e)  { text.setForeground(new Color(214, 214, 214)); }
            });
        }
        if (r.playUri() != null) installDrag(row, () -> List.of(refFor(r)));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height + 2));
        return row;
    }

    private static String sourceSummary(SongGroup g) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Hit h : g.hits()) if (!h.result().source().isEmpty()) names.add(h.result().source());
        return String.join(", ", names);
    }

    // ── Activation ──────────────────────────────────────────────────────────────

    private static boolean isActivatable(SearchResult r) {
        return (r.playUri() != null && r.isSong()) || (r.uri() != null && !r.uri().isBlank());
    }

    /** Play a song hit, or navigate the result's URI. */
    private void activate(SearchResult r) {
        if (r.isSong() && r.playUri() != null) { playHit(r); return; }
        String uri = r.uri();
        if (uri == null || uri.isBlank()) return;
        if (YouTubeUris.isYouTube(uri) || uri.startsWith("spacify:local:")) {
            PlaybackCoordinator.playUri(uri);
        } else {
            getViewStack().navigate(uri);
        }
    }

    /**
     * Play one hit. A hit on a concrete service target (a YouTube link, a local file)
     * plays exactly that; a portable {@code musik:} hit is resolved across the installed
     * services by ISRC and then by title/artist, honouring any saved "Play with…" choice.
     */
    private void playHit(SearchResult r) {
        String uri = r.playUri();
        if (YouTubeUris.isYouTube(uri) || uri.startsWith("spacify:local:")) {
            PlaybackCoordinator.playUri(uri);
            return;
        }
        SongMatcher.Meta m = SongMatcher.parse(r);
        PlaybackCoordinator.resolveAndPlay(
            new PlayRequest(null, r.isrc(), m.title(), r.artist() != null ? r.artist() : m.artistLine(),
                uri, r.durationMs()));
    }

    /** Play a merged entry: by ISRC across services when any source has one, else its first hit. */
    private void playGroup(SongGroup g) {
        String isrc = g.isrc();
        if (isrc != null) {
            PlaybackCoordinator.resolveAndPlay(new PlayRequest(null, isrc, g.title(), g.artist(),
                g.playUri(), g.durationMs()));
        } else {
            playHit(g.primary().result());
        }
    }

    // ── Drag to playlist ────────────────────────────────────────────────────────

    private static PlayableRef refFor(SearchResult r) {
        SongMatcher.Meta m = SongMatcher.parse(r);
        String title = m.version().isEmpty() ? m.title() : m.title() + " (" + m.version() + ")";
        return new PlayableRef(PlayableKind.TRACK, r.playUri(), title,
            r.artist() != null ? r.artist() : m.artistLine(), r.durationMs(), List.of());
    }

    private static PlayableRef refFor(SongGroup g) {
        return new PlayableRef(PlayableKind.TRACK, g.playUri(), g.title(), g.artist(), g.durationMs(), List.of());
    }

    /**
     * Make {@code c} a drag source for playlist drops: it exports the entries as the
     * playable-ref flavors (so the sidebar and open playlists accept it) and as URI
     * text (so other applications can take it).
     */
    private static void installDrag(JComponent c, Supplier<List<PlayableRef>> refs) {
        TransferHandler th = new TransferHandler() {
            @Override public int getSourceActions(JComponent comp) { return COPY; }
            @Override protected java.awt.datatransfer.Transferable createTransferable(JComponent comp) {
                List<PlayableRef> list = refs.get();
                return list == null || list.isEmpty() ? null
                    : new PlayableTransfer.PlayableTransferable(list, false, null);
            }
        };
        c.setTransferHandler(th);
        MouseAdapter drag = new MouseAdapter() {
            private Point press;
            @Override public void mousePressed(MouseEvent e) { press = e.getPoint(); }
            @Override public void mouseDragged(MouseEvent e) {
                if (press != null && press.distance(e.getPoint()) > 6) {
                    press = null;
                    th.exportAsDrag(c, e, TransferHandler.COPY);
                }
            }
        };
        c.addMouseListener(drag);
        c.addMouseMotionListener(drag);
    }

    // ── Small controls ──────────────────────────────────────────────────────────

    /** The darker, rounded, bordered area that lists a merged entry's resolved versions. */
    private static final class RoundedPanel extends JPanel {
        private static final long serialVersionUID = 1L;
        private static final int ARC = 14;

        RoundedPanel() { setOpaque(false); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color bg = ThemeManager.getBackground();
            // Darker than the page (blend toward black); a lighter hairline border.
            Color fill = new Color(Math.round(bg.getRed() * 0.62f), Math.round(bg.getGreen() * 0.62f),
                Math.round(bg.getBlue() * 0.62f));
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, ARC, ARC);
            Color fg = ThemeManager.getForeground();
            g2.setColor(new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 60));
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, ARC, ARC);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** A small coloured pill naming the source service of a version. */
    private static final class SourceBadge extends JLabel {
        private static final long serialVersionUID = 1L;
        private final Color color;

        SourceBadge(String source) {
            super(source.isEmpty() ? "?" : source, SwingConstants.CENTER);
            float hue = (Math.abs(source.hashCode()) % 360) / 360f;
            color = Color.getHSBColor(hue, 0.45f, 0.55f);
            setForeground(Color.WHITE);
            setFont(getFont().deriveFont(Font.BOLD, 10.5f));
            setBorder(BorderFactory.createEmptyBorder(1, 8, 1, 8));
            setOpaque(false);
        }

        @Override public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            return new Dimension(Math.max(d.width, 72), d.height);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.fillRoundRect(0, 1, getWidth(), getHeight() - 2, getHeight(), getHeight());
            g2.dispose();
            super.paintComponent(g);
        }
    }

    private static Icon loadIcon(String resource) {
        java.net.URL url = SearchView.class.getResource(resource);
        return url == null ? null : new ImageIcon(url);
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public String getName() { return "Search"; }
}
