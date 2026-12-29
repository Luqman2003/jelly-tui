package tui;

import api.JellyfinClient;
import api.LoginException;
import api.Server;
import api.dto.AuthResponse;
import artwork.Colors;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import config.Config;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Asks for a server, a username and a password. */
class LoginPage implements View {

    enum Action { NONE, LOG_IN, QUIT }

    /** The search for the server at an address. It starts as soon as the user is done typing it. */
    private record Search(String address, CompletableFuture<Server> server) {}

    private static final int SERVER = 0, USERNAME = 1, PASSWORD = 2, BUTTON = 3;
    private static final String[] LABELS = {"Server", "Username", "Password"};
    private static final int WIDEST = 64;
    private static final int LABEL_WIDTH = 11;

    private final JellyfinClient client;
    private final Runnable onReady;
    private final boolean colorful;
    private final Style style;
    private final List<TextField> fields;
    private int focus;
    private Search search;
    /** What went wrong, or what's happening. */
    private String message;
    private boolean isProblem;

    /**
     * @param saved   an earlier login to fill in what's already known, or null
     * @param problem why the user has to log in again, or null
     */
    LoginPage(JellyfinClient client, Runnable onReady, boolean colorful, Config saved, String problem) {
        this.client = client;
        this.onReady = onReady;
        this.colorful = colorful;
        this.style = colorful ? Style.onTint(Colors.NEUTRAL) : Style.PLAIN;
        String server = saved == null || saved.serverUrl() == null ? "" : saved.serverUrl();
        String username = saved == null || saved.username() == null ? "" : saved.username();
        fields = List.of(new TextField(server, false), new TextField(username, false), new TextField("", true));
        show(problem, true);
        focus = server.isBlank() ? SERVER : username.isBlank() ? USERNAME : PASSWORD;
        if (focus != SERVER) findServer();
    }

    void show(String message, boolean isProblem) {
        this.message = message;
        this.isProblem = isProblem;
    }

    Action handle(KeyStroke key) {
        KeyType type = key.getKeyType();
        if (type == KeyType.Escape || type == KeyType.EOF) return Action.QUIT;
        if (type == KeyType.Tab || type == KeyType.ArrowDown) {
            moveTo((focus + 1) % 4);
        } else if (type == KeyType.ReverseTab || type == KeyType.ArrowUp) {
            moveTo((focus + 3) % 4);
        } else if (type == KeyType.Enter) {
            if (focus >= PASSWORD) return isFilledIn() ? Action.LOG_IN : Action.NONE;
            moveTo(focus + 1);
        } else if (focus != BUTTON) {
            fields.get(focus).handle(key);
            message = null;
        }
        return Action.NONE;
    }

    private void moveTo(int next) {
        if (focus == SERVER && next != SERVER) findServer();
        focus = next;
    }

    private boolean isFilledIn() {
        // The password may be blank: Jellyfin allows accounts without one
        for (int i : new int[]{SERVER, USERNAME}) {
            if (fields.get(i).text().isBlank()) {
                show(i == SERVER ? "Enter the address of your server." : "Enter your username.", true);
                focus = i;
                return false;
            }
        }
        return true;
    }

    /** Looks for the server in the background, unless that has already been done for this address. */
    private void findServer() {
        String address = fields.get(SERVER).text().trim();
        if (address.isEmpty()) {
            search = null;
            return;
        }
        if (search != null && search.address.equals(address) && !search.server.isCompletedExceptionally()) return;
        CompletableFuture<Server> server = CompletableFuture.supplyAsync(() -> {
            try {
                return client.findServer(address);
            } catch (LoginException | InterruptedException e) {
                throw new CompletionException(e);
            }
        });
        search = new Search(address, server);
        server.whenComplete((found, problem) -> onReady.run());
    }

    /** Logs in with what's filled in. Returns null if that doesn't work, and then shows why. */
    Config logIn() throws InterruptedException {
        findServer();
        try {
            Server server = search.server.join();
            useAddressOf(server);
            String username = fields.get(USERNAME).text().trim();
            AuthResponse response = client.auth(username, fields.get(PASSWORD).text(), server.url());
            return new Config(response.user().id(), username, response.accessToken(), server.url());
        } catch (CompletionException e) {
            focus = SERVER;
            show(e.getCause().getMessage(), true);
        } catch (LoginException e) {
            boolean wrongPassword = e.fault == LoginException.Cause.CREDENTIALS;
            if (wrongPassword) fields.get(PASSWORD).set("");
            focus = wrongPassword ? PASSWORD : SERVER;
            show(e.getMessage(), true);
        }
        return null;
    }

    /** Shows the full address, so that the user can see where their password goes. */
    private void useAddressOf(Server server) {
        if (!fields.get(SERVER).text().trim().equals(search.address)) return;
        fields.get(SERVER).set(server.url());
        search = new Search(server.url(), search.server);
    }

    @Override
    public TextColor background() {
        return colorful ? Colors.NEUTRAL.tint() : TextColor.ANSI.DEFAULT;
    }

    @Override
    public void draw(Canvas c) {
        if (search != null && search.server.isDone() && !search.server.isCompletedExceptionally()) useAddressOf(search.server.join());

        int gap = c.height >= 18 ? 1 : 0;
        int width = Math.min(WIDEST, c.width - 4);
        int x = (c.width - width) / 2;
        int y = Math.max(0, (c.height - 9 - 6 * gap) / 2);

        c.bold(x, y, "jelly-tui", style.accent());
        c.text(x + LABEL_WIDTH, y, Canvas.cut("Log in to your Jellyfin server", width - LABEL_WIDTH), style.quiet());
        y += 1 + gap;
        for (int i = SERVER; i <= PASSWORD; i++) {
            boolean focused = i == focus;
            if (focused) c.bold(x, y, LABELS[i], style.accent());
            else c.text(x, y, LABELS[i], style.quiet());
            fields.get(i).draw(c, x + LABEL_WIDTH, y, width - LABEL_WIDTH, focused, style, behindField(focused));
            // Without a background of its own, a field needs something else to show where it is
            if (!colorful) {
                c.text(x + LABEL_WIDTH - 1, y, "[", style.quiet());
                c.text(x + width - 1, y, "]", style.quiet());
            }
            y++;
            if (i == SERVER) drawSearch(c, x + LABEL_WIDTH + 1, y, width - LABEL_WIDTH - 1);
            y += i == SERVER ? 1 + gap : gap;
        }

        boolean onButton = focus == BUTTON;
        c.text(x + LABEL_WIDTH, y, onButton ? "[ Log in ]" : "  Log in  ", onButton ? style.onAccent() : style.text(),
                onButton ? style.accent() : behindField(false), onButton);
        y += 1 + gap;
        if (message != null) {
            for (String line : Canvas.wrap(message, width - LABEL_WIDTH - 1, 3)) {
                c.text(x + LABEL_WIDTH + 1, y++, line, isProblem ? problemColor() : style.quiet());
            }
        }
        drawHelp(c);
    }

    private void drawSearch(Canvas c, int x, int y, int width) {
        if (search == null || !search.address.equals(fields.get(SERVER).text().trim())) return;
        if (!search.server.isDone()) {
            c.text(x, y, "Looking for the server...", style.quiet());
        } else if (search.server.isCompletedExceptionally()) {
            // After trying to log in, the message below says more
            if (message == null || !isProblem) c.text(x, y, Canvas.cut("✗ No Jellyfin server found here", width), problemColor());
        } else {
            Server server = search.server.join();
            String name = server.name() == null || server.name().isBlank() ? "" : server.name() + " · ";
            c.text(x, y, Canvas.cut("✓ " + name + "Jellyfin " + server.version(), width), style.accent());
        }
    }

    private void drawHelp(Canvas c) {
        String[] help = {"Tab", "Next", "Enter", focus >= PASSWORD ? "Log in" : "Next", "Ctrl+U", "Clear", "Esc", "Quit"};
        int x = 2;
        for (int i = 0; i < help.length; i += 2) {
            if (x + help[i].length() + 1 + help[i + 1].length() > c.width - 2) return;
            c.bold(x, c.height - 1, help[i], style.accent());
            c.text(x + help[i].length() + 1, c.height - 1, help[i + 1], style.quiet());
            x += help[i].length() + help[i + 1].length() + 3;
        }
    }

    private TextColor behindField(boolean focused) {
        if (!colorful) return TextColor.ANSI.DEFAULT;
        return focused ? new TextColor.RGB(58, 63, 78) : new TextColor.RGB(38, 42, 52);
    }

    private TextColor problemColor() {
        return colorful ? new TextColor.RGB(255, 150, 140) : TextColor.ANSI.RED;
    }
}
