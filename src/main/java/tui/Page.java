package tui;

import api.dto.MediaItem;
import artwork.ArtworkLoader;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;

import java.util.List;

/** A screen with a list to move through and search. */
abstract class Page {

    /** What the user asked for, when it's more than moving around on the page. */
    enum Action { NONE, OPEN, BACK, REFRESH, QUIT }

    /** Null when the terminal can't show pictures. */
    protected final ArtworkLoader artwork;
    protected List<MediaItem> shown = List.of();
    protected int selected = 0;
    protected String filter = "";
    protected boolean searching = false;
    /** Whether something was played since this was loaded, so that its marks may be wrong. */
    boolean outdated = false;
    /** Shown in place of the help line, while something loads. */
    protected String status;
    private int top = 0;
    private int visibleRows = 1;

    Page(ArtworkLoader artwork) {
        this.artwork = artwork;
    }

    abstract void draw(Canvas c);

    /** The color to fill the window with before drawing. */
    abstract TextColor background();

    /** Replaces what's in the list, staying on the same item if it's still there. */
    abstract void setItems(List<MediaItem> items);

    /** Everything that can be in the list, before searching. */
    protected abstract List<MediaItem> items();

    /** What a search looks at. */
    protected abstract String searchText(MediaItem item);

    void setStatus(String status) {
        this.status = status;
    }

    MediaItem selectedItem() {
        return shown.isEmpty() ? null : shown.get(selected);
    }

    void select(MediaItem item) {
        for (int i = 0; i < shown.size(); i++) {
            if (shown.get(i).id().equals(item.id())) selected = i;
        }
    }

    /** Works out the list again, staying on the same item if it's still there. */
    protected void updateShown() {
        MediaItem before = selectedItem();
        shown = items().stream().filter(item -> filter.isEmpty() || isSubsequenceMatch(filter, searchText(item))).toList();
        selected = Math.max(0, Math.min(selected, shown.size() - 1));
        if (before != null) select(before);
    }

    Action handle(KeyStroke key) {
        KeyType type = key.getKeyType();
        if (type == KeyType.EOF) return Action.QUIT;
        if (type == KeyType.ArrowDown) return move(1);
        if (type == KeyType.ArrowUp) return move(-1);
        if (type == KeyType.PageDown) return move(visibleRows);
        if (type == KeyType.PageUp) return move(-visibleRows);
        if (type == KeyType.Home) return move(-shown.size());
        if (type == KeyType.End) return move(shown.size());

        if (type == KeyType.Escape) {
            if (!searching && filter.isEmpty()) return Action.BACK;
            searching = false;
            search("");
            return Action.NONE;
        }
        if (searching) {
            if (type == KeyType.Enter) {
                searching = false;
            } else if (type == KeyType.Backspace && !filter.isEmpty()) {
                search(filter.substring(0, filter.offsetByCodePoints(filter.length(), -1)));
            } else if (type == KeyType.Character && !key.isCtrlDown() && !key.isAltDown()) {
                search(filter + key.getCharacter());
            }
            return Action.NONE;
        }
        if (type == KeyType.Enter) return shown.isEmpty() ? Action.NONE : Action.OPEN;
        if (type != KeyType.Character || key.isCtrlDown() || key.isAltDown()) return Action.NONE;
        switch (key.getCharacter()) {
            case 'j': return move(1);
            case 'k': return move(-1);
            case 'g': return move(-shown.size());
            case 'G': return move(shown.size());
            case 'r': return Action.REFRESH;
            case 'q': return Action.QUIT;
            case '/':
                searching = true;
                return Action.NONE;
            default: return Action.NONE;
        }
    }

    private Action move(int rows) {
        selected = Math.max(0, Math.min(shown.size() - 1, selected + rows));
        return Action.NONE;
    }

    private void search(String text) {
        boolean clearing = text.isEmpty();
        filter = text;
        updateShown();
        // While typing, the best place to be is the first match. Afterwards, stay on what was found.
        if (!clearing) selected = 0;
    }

    /** Scrolls so that the selected row is in view, and returns the first row to draw. */
    protected int scrollTo(int rows) {
        visibleRows = Math.max(1, rows);
        top = Math.min(top, selected);
        top = Math.max(top, selected - visibleRows + 1);
        top = Math.max(0, Math.min(top, shown.size() - visibleRows));
        return top;
    }

    protected String emptyMessage() {
        return filter.isEmpty() ? "(No items found)" : "(No matches for \"" + filter + "\")";
    }

    /** Draws the keys that work here, or the search box, or what's loading. */
    protected void drawHelp(Canvas c, int x, int y, Style style, String... keysAndNames) {
        if (status != null) {
            c.bold(x, y, Canvas.cut(status, c.width - x - 2), style.strong());
            return;
        }
        if (searching) {
            c.bold(x, y, "/", style.strong());
            c.text(x + 1, y, filter + "▏", style.text());
            return;
        }
        for (int i = 0; i < keysAndNames.length; i += 2) {
            String keys = keysAndNames[i], name = keysAndNames[i + 1];
            if (x + keys.length() + 1 + name.length() > c.width - 2) return;
            c.bold(x, y, keys, style.strong());
            c.text(x + keys.length() + 1, y, name, style.quiet());
            x += keys.length() + name.length() + 3;
        }
    }

    private static boolean isSubsequenceMatch(String search, String target) {
        search = search.toLowerCase();
        target = target.toLowerCase();
        int i = 0;
        for (int j = 0; j < target.length() && i < search.length(); j++) {
            if (target.charAt(j) == search.charAt(i)) i++;
        }
        return i == search.length();
    }

    static String episodeLabel(MediaItem episode) {
        return episode.indexNumber() == null ? episode.name() : "Episode " + episode.indexNumber() + " - " + episode.name();
    }

    /** "Episode 3 · 44 min", leaving out what isn't known. */
    protected static String episodeFacts(MediaItem episode) {
        String number = episode.indexNumber() == null ? "" : "Episode " + episode.indexNumber();
        String length = episode.minutes() == null ? "" : episode.minutes() + " min";
        return number + (number.isEmpty() || length.isEmpty() ? "" : " · ") + length;
    }

    /** What goes at the end of a row: how much of it is left to watch. */
    protected static String state(MediaItem item) {
        // Jellyfin counts a show without any episodes as watched
        if (item.isSeries() && item.childCount() != null && item.childCount() == 0) return "empty";
        if (item.isPlayed()) return "✓";
        if (item.unplayedCount() > 0) return item.unplayedCount() + " new";
        if (item.isEpisode() || item.isMovie()) {
            if (item.progress() > 0) return Math.max(1, Math.round(item.progress() * 100)) + "%";
            return item.minutes() == null ? "" : item.minutes() + "m";
        }
        return "→";
    }

    /** The picture of an item, or the closest thing to it that the server has. */
    protected static ArtworkLoader.Ref artOf(MediaItem item, boolean wide) {
        String primary = item.imageTags() == null ? null : item.imageTags().get("Primary");
        if (primary != null) {
            return wide ? ArtworkLoader.Ref.wide(item.id(), "Primary", primary) : ArtworkLoader.Ref.poster(item.id(), primary);
        }
        if (wide) return backdropOf(item);
        return item.seriesId() == null || item.seriesPrimaryImageTag() == null ? null
                : ArtworkLoader.Ref.poster(item.seriesId(), item.seriesPrimaryImageTag());
    }

    /** The logo of a show, or null if it has none. */
    protected static ArtworkLoader.Ref logoOf(MediaItem show) {
        String logo = show.imageTags() == null ? null : show.imageTags().get("Logo");
        return logo == null ? null : ArtworkLoader.Ref.logo(show.id(), logo);
    }

    protected static ArtworkLoader.Ref backdropOf(MediaItem item) {
        if (item.backdropImageTags() != null && !item.backdropImageTags().isEmpty()) {
            return ArtworkLoader.Ref.wide(item.id(), "Backdrop", item.backdropImageTags().get(0));
        }
        if (item.parentBackdropItemId() != null && item.parentBackdropImageTags() != null && !item.parentBackdropImageTags().isEmpty()) {
            return ArtworkLoader.Ref.wide(item.parentBackdropItemId(), "Backdrop", item.parentBackdropImageTags().get(0));
        }
        return null;
    }
}
