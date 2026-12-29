package tui;

import api.dto.MediaItem;
import artwork.ArtworkLoader;
import artwork.Colors;
import artwork.Picture;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The title page of a show: its name, a wide picture, and the episodes of one season. */
class ShowPage extends Page {

    private record Season(String name, Integer number, List<MediaItem> episodes) {}

    private static final int NARROWEST_WITH_PICTURE = 78;
    private static final int MOST_TITLE_COLUMNS = 50;
    private static final int MOST_TITLE_ROWS = 9;
    private static final int LEAST_TITLE_ROWS = 3;

    final MediaItem show;
    private List<Season> seasons = List.of();
    private int season = 0;
    private Colors colors = Colors.NEUTRAL;
    /** Stays up until the next one is ready, so that moving around doesn't flicker. */
    private Picture picture;

    ShowPage(ArtworkLoader artwork, MediaItem show, List<MediaItem> episodes) {
        super(artwork);
        this.show = show;
        setItems(episodes);
        startWhereTheUserLeftOff();
    }

    @Override
    void setItems(List<MediaItem> episodes) {
        Map<String, Season> found = new LinkedHashMap<>();
        for (MediaItem episode : episodes) {
            String key = episode.seasonId() != null ? episode.seasonId() : "" + episode.seasonNumber();
            found.computeIfAbsent(key, k -> new Season(seasonName(episode), episode.seasonNumber(), new ArrayList<>()))
                    .episodes().add(episode);
        }
        // Specials are season 0, but they're rarely what anyone wants first
        seasons = found.values().stream()
                .sorted(Comparator.comparingInt(s -> s.number() == null || s.number() == 0 ? Integer.MAX_VALUE : s.number()))
                .toList();
        season = Math.max(0, Math.min(season, seasons.size() - 1));
        updateShown();
    }

    private static String seasonName(MediaItem episode) {
        if (episode.seasonName() != null) return episode.seasonName();
        return episode.seasonNumber() == null ? "Episodes" : "Season " + episode.seasonNumber();
    }

    private void startWhereTheUserLeftOff() {
        MediaItem start = null;
        int startSeason = 0;
        for (int i = 0; i < seasons.size(); i++) {
            for (MediaItem episode : seasons.get(i).episodes()) {
                if (episode.isPlayed()) continue;
                boolean started = episode.progress() > 0;
                if (start == null || (started && start.progress() == 0)) {
                    start = episode;
                    startSeason = i;
                }
            }
        }
        season = startSeason;
        updateShown();
        if (start != null) select(start);
    }

    @Override
    protected List<MediaItem> items() {
        return seasons.isEmpty() ? List.of() : seasons.get(season).episodes();
    }

    @Override
    protected String searchText(MediaItem item) {
        return episodeLabel(item);
    }

    @Override
    public TextColor background() {
        if (artwork == null) return TextColor.ANSI.DEFAULT;
        Colors found = artwork.colors(colorSource());
        if (found != null) colors = found;
        return colors.tint();
    }

    /** The picture that the page's colors come from. It stays the same for every episode. */
    private ArtworkLoader.Ref colorSource() {
        ArtworkLoader.Ref backdrop = backdropOf(show);
        return backdrop != null ? backdrop : artOf(show, false);
    }

    @Override
    Action handle(KeyStroke key) {
        if (!searching) {
            boolean plain = key.getKeyType() == KeyType.Character && !key.isCtrlDown() && !key.isAltDown();
            if (key.getKeyType() == KeyType.ArrowRight || (plain && key.getCharacter() == 'l')) return changeSeason(1);
            if (key.getKeyType() == KeyType.ArrowLeft || (plain && key.getCharacter() == 'h')) return changeSeason(-1);
        }
        return super.handle(key);
    }

    private Action changeSeason(int by) {
        int next = Math.max(0, Math.min(seasons.size() - 1, season + by));
        if (next != season) {
            season = next;
            shown = List.of();
            selected = 0;
            updateShown();
        }
        return Action.NONE;
    }

    @Override
    public void draw(Canvas c) {
        Style style = artwork == null ? Style.PLAIN : Style.onTint(colors);
        boolean hasPicture = artwork != null && c.width >= NARROWEST_WITH_PICTURE;
        double cell = artwork == null ? 2 : artwork.cellShape();

        // The top part is the title and the picture; the episodes get at least the last ten rows
        int topRows = Math.max(8, Math.min((int) Math.round(c.height * 0.58), c.height - 10));
        int pictureColumns = (int) Math.min(c.width * 5 / 8, Math.round(topRows * cell * 16 / 9));
        int textWidth = Math.min(70, hasPicture ? c.width - pictureColumns - 2 : c.width - 4);

        if (hasPicture) drawPicture(c, c.width - pictureColumns, pictureColumns, topRows);
        drawTitle(c, textWidth, topRows, hasPicture ? c.width - pictureColumns - 2 : c.width - 4, style);
        drawSeasons(c, topRows + 1, style);
        drawEpisodes(c, topRows + 2, c.height - 2 - (topRows + 2), style);

        List<String> help = new ArrayList<>(List.of("/", "Search", "j k", "Move"));
        if (seasons.size() > 1) help.addAll(List.of("h l", "Season"));
        help.addAll(List.of("Enter", "Play", "r", "Refresh", "q", "Quit", "Esc", "Back"));
        drawHelp(c, 2, c.height - 1, style, help.toArray(new String[0]));
    }

    private void drawPicture(Canvas c, int x, int columns, int rows) {
        // The edges fade into the background, so its color has to be known first
        TextColor.RGB fadeInto = colors.tint();
        if (artwork.colors(colorSource()) == null) return;

        ArtworkLoader.Ref ref = selectedItem() == null ? null : artOf(selectedItem(), true);
        if (ref == null || artwork.hasFailed(ref)) ref = backdropOf(show);
        Picture ready = artwork.picture(ref, columns, rows, fadeInto);
        if (ready != null) picture = ready;
        else if (picture != null && (picture.columns() != columns || picture.rows() != rows)) picture = null;
        if (ref == null || artwork.hasFailed(ref)) picture = null;
        if (picture != null) c.picture(picture, x, 0);

        for (int step : new int[]{1, -1, 2}) {
            int i = selected + step;
            if (i >= 0 && i < shown.size()) artwork.prepare(artOf(shown.get(i), true), columns, rows, fadeInto);
        }
    }

    private void drawTitle(Canvas c, int width, int rows, int titleWidth, Style style) {
        // Leave room under the title for the facts and a few lines of summary
        int y = 1 + drawName(c, Math.min(MOST_TITLE_COLUMNS, titleWidth), Math.min(MOST_TITLE_ROWS, rows - 8), width, style) + 1;

        MediaItem episode = selectedItem();
        if (episode == null) {
            c.bold(2, y++, Canvas.cut(showFacts(), width), style.accent());
            if (show.overview() != null) c.paragraph(2, y, width, rows - y, show.overview(), style.text());
            return;
        }
        c.bold(2, y++, Canvas.cut(episodeFacts(episode), width), style.accent());
        if (hasOwnName(episode)) {
            for (String line : Canvas.wrap(episode.name(), width, 2)) c.bold(2, y++, line, style.text());
        }
        String overview = episode.overview() != null && !episode.overview().isBlank() ? episode.overview() : show.overview();
        if (overview != null) c.paragraph(2, y, width, rows - y, overview, style.quiet());
    }

    /** Draws the show's logo or name, and returns how many rows it takes. */
    private int drawName(Canvas c, int mostColumns, int mostRows, int width, Style style) {
        if (artwork != null && artwork.isSharp() && mostRows >= LEAST_TITLE_ROWS) {
            // The title is drawn on the page's color, so that has to be known first
            if (artwork.colors(colorSource()) == null) return mostRows;
            Picture title = artwork.title(logoOf(show), show.name(), mostColumns, mostRows, colors);
            if (title != null) {
                c.picture(title, 2, 1);
                return title.rows();
            }
            if (!artwork.isPlainTitle(logoOf(show), show.name(), mostColumns, mostRows, colors)) return mostRows;
        }
        List<String> lines = Canvas.wrap(show.name(), width, 3);
        int longest = 0;
        for (int i = 0; i < lines.size(); i++) {
            c.bold(2, 1 + i, lines.get(i), style.text());
            longest = Math.max(longest, Canvas.columns(lines.get(i)));
        }
        c.text(2, 1 + lines.size(), "━".repeat(longest), style.accent());
        return lines.size() + 1;
    }

    /** Servers that don't know an episode's name often use the show's name instead. */
    private boolean hasOwnName(MediaItem episode) {
        return episode.indexNumber() == null || !show.name().equalsIgnoreCase(episode.name());
    }

    private String showFacts() {
        String year = show.productionYear() == null ? "" : show.productionYear().toString();
        String genre = show.genres() == null || show.genres().isEmpty() ? "" : show.genres().get(0);
        return year + (year.isEmpty() || genre.isEmpty() ? "" : " · ") + genre;
    }

    private void drawSeasons(Canvas c, int y, Style style) {
        if (seasons.isEmpty()) return;
        // Start late enough that the current season is in view
        int first = season;
        int room = c.width - 6 - Canvas.columns(seasons.get(season).name());
        while (first > 0 && room - Canvas.columns(seasons.get(first - 1).name()) - 3 >= 0) {
            first--;
            room -= Canvas.columns(seasons.get(first).name()) + 3;
        }
        int x = 2;
        for (int i = first; i < seasons.size(); i++) {
            String name = seasons.get(i).name();
            if (i > first && x + Canvas.columns(name) > c.width - 2) return;
            if (i == season) c.bold(x, y, name, style.accent());
            else c.text(x, y, name, style.quiet());
            x += Canvas.columns(name) + 3;
        }
    }

    private void drawEpisodes(Canvas c, int y, int rows, Style style) {
        if (shown.isEmpty()) {
            c.text(3, y, Canvas.cut(emptyMessage(), c.width - 6), style.text());
            return;
        }
        int barWidth = 12;
        int first = scrollTo(rows);
        for (int i = first; i < Math.min(shown.size(), first + rows); i++, y++) {
            MediaItem episode = shown.get(i);
            boolean on = i == selected;
            TextColor behind = on ? style.accent() : c.background;
            if (on) c.fill(1, y, c.width - 2, 1, behind);
            String number = episode.indexNumber() == null ? "" : episode.indexNumber().toString();
            c.text(3, y, number, on ? style.onAccent() : style.accent(), behind, true);

            boolean started = episode.progress() > 0 && episode.progress() < 1;
            String state = started && episode.minutes() != null ? episode.minutes() + "m" : state(episode);
            int stateAt = c.width - 3 - Canvas.columns(state);
            c.text(stateAt, y, state, on ? style.onAccent() : style.quiet(), behind, false);
            int barAt = c.width - 9 - barWidth;
            if (started) {
                c.progressBar(barAt, y, barWidth, episode.progress(), on ? style.onAccent() : style.accent(), style.line(), behind);
            }
            int nameAt = Math.max(7, 4 + number.length() + 1);
            c.text(nameAt, y, Canvas.cut(hasOwnName(episode) ? episode.name() : "Episode " + episode.indexNumber(), (started ? barAt : c.width - 9) - nameAt - 1),
                    on ? style.onAccent() : episode.isPlayed() ? style.quiet() : style.text(), behind, on);
        }
    }
}
