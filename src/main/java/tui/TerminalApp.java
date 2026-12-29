package tui;

import api.JellyfinClient;
import api.dto.ItemsResponse;
import api.dto.MediaItem;
import artwork.ArtworkLoader;
import artwork.ArtworkScreen;
import artwork.Colors;
import artwork.ImageProtocol;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;
import com.googlecode.lanterna.terminal.Terminal;
import config.Config;
import config.ConfigManager;
import player.MpvLauncher;
import player.PlaybackReporter;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

public class TerminalApp {

    private static final int POLL_MILLIS = 15;

    private final JellyfinClient client;
    private final ConfigManager configManager;
    private final MpvLauncher player = new MpvLauncher();
    private final Deque<Page> pages = new ArrayDeque<>();
    private ArtworkScreen screen;
    private ArtworkLoader artwork;
    /** Set by the artwork threads when there's something new to draw. */
    private volatile boolean needsDrawing = true;

    public TerminalApp(JellyfinClient client, ConfigManager configManager) {
        this.client = client;
        this.configManager = configManager;
    }

    /** @param saved the login from last time, or null if there is none */
    public void run(Config saved) throws IOException {
        ImageProtocol protocol = ImageProtocol.detect(System.getenv());
        Terminal terminal = new DefaultTerminalFactory().createTerminal();
        double cellShape = protocol.isSharp()
                ? ArtworkScreen.askCellShape(System.in, System.out) : ArtworkScreen.USUAL_CELL_SHAPE;
        screen = new ArtworkScreen(terminal, protocol, System.out);
        screen.startScreen();
        screen.setCursorPosition(null);
        // Without this, a Ctrl+C or other abrupt JVM exit skips the finally
        // block below and leaves the terminal stuck in raw/alternate-screen mode.
        Thread restoreTerminalHook = new Thread(() -> {
            try {
                screen.stopScreen();
            } catch (Exception ignored) {
            }
        });
        Runtime.getRuntime().addShutdownHook(restoreTerminalHook);
        try {
            if (protocol != ImageProtocol.OFF) {
                Path folder = Path.of(System.getProperty("user.home"), ".cache", "jelly-tui");
                artwork = new ArtworkLoader(client, folder, protocol.isSharp(), cellShape, () -> needsDrawing = true);
            }
            Config config = signIn(saved);
            if (config == null) return;
            ItemsResponse library = loadLibraries();
            if (library == null) return;
            String username = config.username();
            String title = username != null && !username.isEmpty() ? "Jellyfin TUI - " + username : "Jellyfin TUI";
            pages.push(new ListPage(artwork, title, library.mediaItems(), null));
            needsDrawing = true;
            browse();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            screen.stopScreen();
            Runtime.getRuntime().removeShutdownHook(restoreTerminalHook);
        }
    }

    /** Uses the saved login if it still works, and asks for a new one otherwise. Returns null if the user would rather quit. */
    private Config signIn(Config saved) throws IOException, InterruptedException {
        String problem = null;
        while (saved != null) {
            View waiting = new Notice("Connecting to " + saved.serverUrl() + "...", artwork != null);
            draw(waiting);
            JellyfinClient.Session session = client.checkSession(saved);
            if (session == JellyfinClient.Session.VALID) {
                client.loadSession(saved);
                return saved;
            }
            if (session == JellyfinClient.Session.EXPIRED) {
                problem = "Your login has expired. Please log in again.";
                break;
            }
            int choice = ask(waiting, "Can't Connect", "Couldn't reach " + saved.serverUrl() + ". Is the server running, and are you online?",
                    "Try again", "Change server", "Quit");
            if (choice == 2) return null;
            if (choice == 1) break;
        }

        LoginPage page = new LoginPage(client, () -> needsDrawing = true, artwork != null, saved, problem);
        needsDrawing = true;
        while (true) {
            LoginPage.Action action = page.handle(nextKey(() -> draw(page)));
            needsDrawing = true;
            if (action == LoginPage.Action.QUIT && ask(page, "Quit", "Are you sure you want to quit?", "Yes", "No") == 0) return null;
            if (action != LoginPage.Action.LOG_IN) continue;
            page.show("Logging in...", false);
            draw(page);
            Config config = page.logIn();
            if (config == null) continue;
            if (!configManager.save(config)) {
                screen.refresh(Screen.RefreshType.COMPLETE);
                ask(page, "Warning", "Your login couldn't be saved, so you'll have to log in again next time.", "OK");
            }
            return config;
        }
    }

    /** Returns null if that doesn't work and the user gives up. */
    private ItemsResponse loadLibraries() throws IOException, InterruptedException {
        View waiting = new Notice("Loading your libraries...", artwork != null);
        while (true) {
            draw(waiting);
            ItemsResponse library = client.getLibraries();
            if (library != null && library.mediaItems() != null) return library;
            // The client may have printed what went wrong over the page
            screen.refresh(Screen.RefreshType.COMPLETE);
            if (ask(waiting, "Error", "Failed to load your libraries. Please check your connection.", "Try again", "Quit") != 0) return null;
        }
    }

    private void browse() throws IOException, InterruptedException {
        while (true) {
            Page page = pages.peek();
            KeyStroke key = nextKey(() -> draw(page));
            switch (page.handle(key)) {
                case OPEN -> open(page, page.selectedItem());
                case REFRESH -> refresh(page);
                case BACK -> {
                    if (pages.size() > 1) pages.pop();
                    if (pages.peek().outdated) update(pages.peek());
                }
                case QUIT -> {
                    if (key.getKeyType() == KeyType.EOF
                            || ask(page, "Quit", "Are you sure you want to quit?", "Yes", "No") == 0) return;
                }
                case NONE -> { }
            }
            needsDrawing = true;
        }
    }

    private interface Drawing {
        void draw() throws IOException;
    }

    /** Waits for a key, drawing again whenever artwork arrives or the window changes size. */
    private KeyStroke nextKey(Drawing drawing) throws IOException, InterruptedException {
        while (true) {
            // Keys go first: sending a picture takes a moment, and there's no use in one that's already been moved past
            KeyStroke key = screen.pollInput();
            if (key != null) return key;
            if (screen.doResizeIfNecessary() != null) needsDrawing = true;
            if (needsDrawing) {
                needsDrawing = false;
                drawing.draw();
            } else {
                Thread.sleep(POLL_MILLIS);
            }
        }
    }

    private void draw(View page) throws IOException {
        drawPage(page, false);
        screen.refresh();
    }

    private Canvas drawPage(View page, boolean underDialog) {
        Canvas canvas = new Canvas(screen, page.background(), underDialog);
        page.draw(canvas);
        return canvas;
    }

    private void open(Page page, MediaItem item) throws IOException, InterruptedException {
        if (item.isMovie()) {
            play(page, item, item.name());
        } else if (item.isEpisode()) {
            playEpisodes(page, item);
        } else {
            showStatus(page, "Loading " + item.name() + "...");
            ItemsResponse inside = item.isSeries() ? client.getEpisodes(item.id()) : client.getItems(item.id());
            page.setStatus(null);
            if (inside == null || inside.mediaItems() == null) {
                showError(page, "Failed to load items. Please check your connection and try again.");
            } else if (item.isSeries()) {
                pages.push(new ShowPage(artwork, item, inside.mediaItems()));
            } else {
                pages.push(new ListPage(artwork, item.name(), inside.mediaItems(), item.id()));
            }
        }
    }

    private void refresh(Page page) throws IOException, InterruptedException {
        if (artwork != null) artwork.forgetFailures();
        showStatus(page, "Refreshing...");
        ItemsResponse latest = fetch(page);
        page.setStatus(null);
        if (latest == null) showError(page, "Failed to refresh. Please check your connection and try again.");
        else page.setItems(latest.mediaItems());
    }

    /** Refreshes what has been watched. If that fails the page is still usable, so it isn't worth an error. */
    private void update(Page page) throws IOException {
        showStatus(page, "Updating...");
        ItemsResponse latest = fetch(page);
        page.setStatus(null);
        if (latest != null) page.setItems(latest.mediaItems());
        // The client may have printed what went wrong over the page
        else screen.refresh(Screen.RefreshType.COMPLETE);
    }

    /** Loads what's on a page again. Returns null if that didn't work. */
    private ItemsResponse fetch(Page page) {
        page.outdated = false;
        ItemsResponse latest;
        if (page instanceof ShowPage showPage) latest = client.getEpisodes(showPage.show.id());
        else if (((ListPage) page).parentId == null) latest = client.getLibraries();
        else latest = client.getItems(((ListPage) page).parentId);
        return latest == null || latest.mediaItems() == null ? null : latest;
    }

    private void showStatus(Page page, String status) throws IOException {
        page.setStatus(status);
        draw(page);
    }

    private void showError(Page page, String text) throws IOException, InterruptedException {
        // The client may have printed what went wrong over the page
        screen.refresh(Screen.RefreshType.COMPLETE);
        ask(page, "Error", text, "OK");
    }

    /** Plays an episode, then offers the one after it, for as long as the user keeps saying yes. */
    private void playEpisodes(Page page, MediaItem episode) throws IOException, InterruptedException {
        while (play(page, episode, Page.episodeLabel(episode))) {
            MediaItem next = episodeAfter(episode, page.items());
            if (next == null) return;
            if (ask(page, "Next Episode", "Play " + Page.episodeLabel(next) + "?", "Yes", "No") != 0) return;
            episode = next;
            page.select(episode);
        }
    }

    private static MediaItem episodeAfter(MediaItem episode, List<MediaItem> items) {
        // Compare ids, because playing an episode changes what has been watched of it
        for (int i = 0; i + 1 < items.size(); i++) {
            if (items.get(i).id().equals(episode.id())) return items.get(i + 1).isEpisode() ? items.get(i + 1) : null;
        }
        return null;
    }

    /** Returns whether it played without problems. */
    private boolean play(Page page, MediaItem item, String label) throws IOException, InterruptedException {
        // The user may have watched some of it on another device since the page was loaded
        showStatus(page, "Loading " + label + "...");
        MediaItem latest = client.getItem(item.id());
        page.setStatus(null);
        if (latest != null && latest.userData() != null) item = latest;

        Double startAt = null;
        if (item.resumeAt() > 0) {
            int choice = ask(page, "Continue Watching", "You stopped at " + clock(item.resumeAt()) + ".", "Resume", "Start over", "Cancel");
            if (choice == 2) return false;
            startAt = choice == 0 ? item.resumeAt() : 0;
        }

        // mpv writes to the same terminal, so leave it an empty screen
        Canvas canvas = new Canvas(screen, TextColor.ANSI.DEFAULT, false);
        canvas.text(0, 0, "Playing " + label + "...", TextColor.ANSI.DEFAULT);
        screen.refresh();
        PlaybackReporter reporter = new PlaybackReporter(client, item);
        int exitCode = player.play(client.getStreamUrl(item.id()), client.getStreamHeader(), label, startAt, reporter::update);

        page.setStatus(reporter.hasPlayed() ? "Saving your place..." : null);
        drawPage(page, false);
        screen.refresh(Screen.RefreshType.COMPLETE);
        boolean saved = reporter.finish();
        page.setStatus(null);
        if (reporter.hasPlayed()) {
            for (Page each : pages) each.outdated = true;
            update(page);
        }
        if (!saved) ask(page, "Playback Warning", "Your place couldn't be saved, because the server didn't respond.", "OK");

        if (exitCode == 0) return true;
        if (exitCode == -1) ask(page, "Error", "mpv is not installed. Install it from https://mpv.io", "OK");
        else ask(page, "Playback Warning", "mpv exited with a non-zero status (code " + exitCode + ").", "OK");
        return false;
    }

    /** 754 seconds is 12:34. */
    private static String clock(double seconds) {
        long s = (long) seconds;
        return s < 3600 ? String.format("%d:%02d", s / 60, s % 60) : String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    /** Shows a dialog on top of the page, and returns which button was chosen. Esc chooses the last one. */
    private int ask(View page, String title, String text, String... buttons) throws IOException, InterruptedException {
        int[] chosen = {0};
        needsDrawing = true;
        while (true) {
            KeyStroke key = nextKey(() -> {
                drawDialog(drawPage(page, true), title, text, buttons, chosen[0]);
                screen.refresh();
            });
            KeyType type = key.getKeyType();
            char letter = type == KeyType.Character ? Character.toLowerCase(key.getCharacter()) : 0;
            needsDrawing = true;
            if (type == KeyType.Enter) return chosen[0];
            if (type == KeyType.Escape || type == KeyType.EOF) return buttons.length - 1;
            if (type == KeyType.ArrowRight || type == KeyType.Tab || letter == 'l') chosen[0] = (chosen[0] + 1) % buttons.length;
            if (type == KeyType.ArrowLeft || type == KeyType.ReverseTab || letter == 'h') {
                chosen[0] = (chosen[0] + buttons.length - 1) % buttons.length;
            }
            for (int i = 0; i < buttons.length; i++) {
                if (letter != 0 && letter == Character.toLowerCase(buttons[i].charAt(0))) return i;
            }
        }
    }

    private void drawDialog(Canvas c, String title, String text, String[] buttons, int chosen) {
        Style style = artwork == null ? Style.PLAIN : Style.onTint(Colors.NEUTRAL);
        TextColor background = artwork == null ? TextColor.ANSI.DEFAULT : Colors.NEUTRAL.tint();
        List<String> lines = Canvas.wrap(text, Math.min(60, c.width - 6), 4);
        int inside = title.length() + 2;
        for (String line : lines) inside = Math.max(inside, Canvas.columns(line));
        int buttonsWidth = -2;
        for (String button : buttons) buttonsWidth += button.length() + 6;
        inside = Math.max(inside, buttonsWidth);

        int width = inside + 6, height = lines.size() + 5;
        int x = Math.max(0, (c.width - width) / 2), y = Math.max(0, (c.height - height) / 2);
        c.fill(x, y, width, height, background);
        c.box(x, y, width, height, style.line(), background);
        c.text(x + 2, y, " " + title + " ", style.accent(), background, true);
        for (int i = 0; i < lines.size(); i++) c.text(x + 3, y + 2 + i, lines.get(i), style.text(), background, false);
        int buttonAt = x + width - 3 - buttonsWidth;
        for (int i = 0; i < buttons.length; i++) {
            String button = (i == chosen ? "[ " : "  ") + buttons[i] + (i == chosen ? " ]" : "  ");
            c.text(buttonAt, y + height - 2, button, i == chosen ? style.onAccent() : style.text(),
                    i == chosen ? style.accent() : background, i == chosen);
            buttonAt += button.length() + 2;
        }
    }
}
