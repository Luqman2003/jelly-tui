package tui;

import api.dto.MediaItem;
import artwork.ArtworkLoader;
import artwork.Colors;
import artwork.Picture;
import com.googlecode.lanterna.TextColor;

import java.util.ArrayList;
import java.util.List;

/** A list, with a panel beside it about the selected item. */
class ListPage extends Page {

    private static final int NARROWEST_WITH_PANEL = 78;

    /** Null for the list of libraries. */
    final String parentId;
    private final String title;
    private List<MediaItem> items;
    private Colors colors = Colors.NEUTRAL;

    ListPage(ArtworkLoader artwork, String title, List<MediaItem> items, String parentId) {
        super(artwork);
        this.title = title;
        this.parentId = parentId;
        setItems(items);
    }

    @Override
    void setItems(List<MediaItem> items) {
        this.items = items;
        updateShown();
    }

    @Override
    protected List<MediaItem> items() {
        return items;
    }

    @Override
    protected String searchText(MediaItem item) {
        return item.isEpisode() ? episodeLabel(item) : name(item);
    }

    @Override
    public TextColor background() {
        return TextColor.ANSI.DEFAULT;
    }

    private static String name(MediaItem item) {
        if (item.isEpisode()) return item.indexNumber() == null ? item.name() : item.indexNumber() + "  " + item.name();
        return item.isMovie() && item.productionYear() != null ? item.name() + " (" + item.productionYear() + ")" : item.name();
    }

    @Override
    public void draw(Canvas c) {
        boolean hasPanel = c.width >= NARROWEST_WITH_PANEL && selectedItem() != null;
        int panelWidth = Math.max(31, Math.min(62, c.width * 2 / 5));
        int divider = c.width - panelWidth - 4;

        // The colors come from the artwork, so work them out first
        if (artwork != null && selectedItem() != null) {
            ArtworkLoader.Ref ref = artOf(selectedItem(), isWide(selectedItem()));
            Colors found = ref == null ? Colors.NEUTRAL : hasPanel ? artwork.colors(ref) : colors;
            if (found != null) colors = found;
        }
        Style style = artwork == null ? Style.PLAIN : Style.onTerminal(colors);

        c.box(0, 0, c.width, c.height, style.line(), c.background);
        String count = items.isEmpty() ? "" : " (" + items.size() + (items.size() == 1 ? " item)" : " items)");
        c.bold(2, 0, " " + Canvas.cut(title, c.width - 6 - count.length()) + count + " ", style.text());

        drawList(c, hasPanel ? divider : c.width - 1, style);
        if (hasPanel) {
            c.verticalLine(divider, 2, c.height - 5, style.line(), c.background);
            drawPanel(c, selectedItem(), divider + 2, panelWidth, style);
        }
        boolean episodes = selectedItem() != null && (selectedItem().isEpisode() || selectedItem().isMovie());
        drawHelp(c, 2, c.height - 2, style, "/", "Search", "j k", "Move", "g G", "Top/Bottom",
                "Enter", episodes ? "Play" : "Open", "r", "Refresh", "q", "Quit", "Esc", "Back");
    }

    private void drawList(Canvas c, int right, Style style) {
        if (shown.isEmpty()) {
            c.text(3, 2, Canvas.cut(emptyMessage(), right - 4), style.text());
            return;
        }
        int rows = c.height - 5;
        int first = scrollTo(rows);
        for (int i = first; i < Math.min(shown.size(), first + rows); i++) {
            MediaItem item = shown.get(i);
            int y = 2 + i - first;
            boolean on = i == selected;
            TextColor behind = on ? style.accent() : c.background;
            if (on) c.fill(1, y, right - 1, 1, behind);
            String state = state(item);
            int stateAt = right - 2 - Canvas.columns(state);
            c.text(3, y, Canvas.cut(name(item), stateAt - 5), on ? style.onAccent() : isDone(item) ? style.quiet() : style.text(), behind, on);
            c.text(stateAt, y, state, on ? style.onAccent() : style.quiet(), behind, false);
        }
    }

    private static boolean isDone(MediaItem item) {
        return state(item).equals("✓");
    }

    /** Whether the item's picture is a still or a banner, not a poster. */
    private static boolean isWide(MediaItem item) {
        return item.isEpisode() || isLibrary(item);
    }

    private static boolean isLibrary(MediaItem item) {
        return "CollectionFolder".equals(item.type()) || "UserView".equals(item.type());
    }

    private void drawPanel(Canvas c, MediaItem item, int x, int width, Style style) {
        boolean wide = isWide(item);
        ArtworkLoader.Ref ref = artOf(item, wide);
        int bottom = c.height - 3;
        int pictureRows = 0, pictureColumns = 0;
        if (artwork != null) {
            double cell = artwork.cellShape();
            // A poster leaves room beside it for the facts, and either leaves room below for the summary
            pictureColumns = wide ? width : width - 11;
            pictureRows = (int) Math.round(pictureColumns / cell * (wide ? 9 / 16.0 : 3 / 2.0));
            int most = c.height - (wide ? 13 : 9);
            if (pictureRows > most) {
                pictureRows = most;
                pictureColumns = Math.min(pictureColumns, (int) Math.round(pictureRows * cell * (wide ? 16 / 9.0 : 2 / 3.0)));
            }
            if (ref != null && !artwork.hasFailed(ref)) {
                Picture picture = artwork.picture(ref, pictureColumns, pictureRows, null);
                if (picture != null) c.picture(picture, x, 2);
                prepareNeighbors(pictureColumns, pictureRows, wide);
                if (item.isSeries()) {
                    // So that its page looks finished as soon as it opens
                    artwork.download(logoOf(item));
                    artwork.download(backdropOf(item));
                }
            } else {
                pictureRows = 0;
            }
        }

        boolean beside = pictureRows > 0 && !wide;
        int y = 2;
        if (beside) {
            int factsAt = x + pictureColumns + 1;
            for (String fact : facts(item)) {
                c.text(factsAt, y++, Canvas.cut(fact, x + width - factsAt), style.quiet());
            }
            y = pictureRows + 3;
        } else {
            if (pictureRows > 0) y = pictureRows + 3;
            for (String line : Canvas.wrap(item.name(), width, 2)) c.bold(x, y++, line, style.strong());
            for (String fact : item.isEpisode() ? List.of(episodeFacts(item)) : facts(item)) {
                c.text(x, y++, Canvas.cut(fact, width), style.quiet());
            }
            if (item.progress() > 0 && item.progress() < 1) {
                c.progressBar(x, y++, width, item.progress(), style.strong(), style.line(), c.background);
            }
            y++;
        }
        if (item.overview() != null) c.paragraph(x, y, width, bottom - y, item.overview(), style.text());
    }

    private static List<String> facts(MediaItem item) {
        List<String> facts = new ArrayList<>();
        if (item.productionYear() != null) facts.add(item.productionYear().toString());
        if (item.genres() != null && !item.genres().isEmpty()) facts.add(item.genres().get(0));
        if (item.minutes() != null && item.isMovie()) facts.add(item.minutes() + " min");
        // For a library, the server's count has nothing to do with how many items are in the list
        if (!isLibrary(item) && item.childCount() != null && item.childCount() > 0) {
            String unit = item.isSeries() ? "season" : "Season".equals(item.type()) ? "episode" : "item";
            facts.add(item.childCount() + " " + unit + (item.childCount() == 1 ? "" : "s"));
        }
        if (item.rating() != null) facts.add(String.format("%.1f / 10", item.rating()));
        return facts;
    }

    private void prepareNeighbors(int columns, int rows, boolean wide) {
        for (int step : new int[]{1, -1, 2, -2}) {
            int i = selected + step;
            if (i >= 0 && i < shown.size() && isWide(shown.get(i)) == wide) {
                artwork.prepare(artOf(shown.get(i), wide), columns, rows, null);
            }
        }
    }
}
