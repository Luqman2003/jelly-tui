package tui;

import api.JellyfinClient;
import api.dto.ItemsResponse;
import api.dto.MediaItem;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.graphics.SimpleTheme;
import com.googlecode.lanterna.graphics.Theme;
import com.googlecode.lanterna.gui2.*;
import com.googlecode.lanterna.gui2.dialogs.MessageDialogBuilder;
import com.googlecode.lanterna.gui2.dialogs.MessageDialogButton;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;
import player.MpvLauncher;
import tui.dto.ScreenState;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class TerminalApp {

    private JellyfinClient client;
    private boolean quitSelected = false;
    private boolean refreshRequested = false;
    Deque<ScreenState> stack;
    private final Theme theme = SimpleTheme.makeTheme(
            true, // activeIsBold
            TextColor.ANSI.DEFAULT, // baseForeground
            TextColor.ANSI.DEFAULT, // baseBackground
            TextColor.ANSI.DEFAULT, // editableForeground
            TextColor.ANSI.DEFAULT, // editableBackground
            TextColor.ANSI.BLUE, // selectedForeground
            TextColor.ANSI.DEFAULT, // selectedBackground
            TextColor.ANSI.DEFAULT  // guiBackground
    );
    MpvLauncher player;

    private final String username;

    public TerminalApp(JellyfinClient client, String username) {
        this.client = client;
        this.username = username;
        this.stack = new ArrayDeque<>();
        this.player = new MpvLauncher();
    }

    public void run(ItemsResponse library) throws IOException {
        Screen screen = new DefaultTerminalFactory().createScreen();
        screen.startScreen();
        // Without this, a Ctrl+C or other abrupt JVM exit skips the finally
        // block below and leaves the terminal stuck in raw/alternate-screen mode.
        Thread restoreTerminalHook = new Thread(() -> {
            try {
                screen.stopScreen();
            } catch (Exception ignored) {
            }
        });
        Runtime.getRuntime().addShutdownHook(restoreTerminalHook);
        WindowBasedTextGUI gui = new MultiWindowTextGUI(screen);
        String title = username != null && !username.isEmpty() ? "Jellyfin TUI - " + username : "Jellyfin TUI";
        MediaItem selected;
        List<MediaItem> currItems = library.mediaItems();
        String currentParentId = null;

        try {
            while (true) {
                selected = showListScreen(title, currItems, gui, !stack.isEmpty());

                if (quitSelected) {
                    break;
                }

                if (refreshRequested) {
                    refreshRequested = false;
                    ItemsResponse refreshed = currentParentId == null
                            ? client.getLibraries()
                            : client.getItems(currentParentId);
                    if (refreshed == null || refreshed.mediaItems() == null) {
                        new MessageDialogBuilder()
                                .setTitle("Error")
                                .setText("Failed to refresh. Please check your connection and try again.")
                                .addButton(MessageDialogButton.OK)
                                .build()
                                .showDialog(gui);
                        continue;
                    }
                    currItems = refreshed.mediaItems();
                    continue;
                }

                if (selected == null) {
                    // back was chosen
                    ScreenState prev = stack.pop();
                    title = prev.title();
                    currItems = prev.items();
                    currentParentId = prev.parentId();
                    continue;
                }

                if (selected.type().equals("Movie")) {
                    String streamUrl = client.getStreamUrl(selected.id());
                    screen.clear();
                    screen.newTextGraphics().putString(0, 0, "Playing " + selected.name() + "...");
                    screen.refresh();
                    int exitCode = player.play(streamUrl, selected.name());
                    screen.clear();
                    screen.refresh(Screen.RefreshType.COMPLETE);
                    if (exitCode != 0) {
                        showPlaybackProblem(exitCode, gui);
                    }
                    continue;
                }

                if (selected.type().equals("Episode")) {
                    MediaItem episodeToPlay = selected;

                    while (episodeToPlay != null) {
                        String streamUrl = client.getStreamUrl(episodeToPlay.id());
                        String episodeLabel = "Episode " + episodeToPlay.indexNumber() + " - " + episodeToPlay.name();
                        screen.clear();
                        screen.newTextGraphics().putString(0, 0, "Playing " + episodeLabel + "...");
                        screen.refresh();
                        int exitCode = player.play(streamUrl, episodeLabel);
                        screen.clear();
                        screen.refresh(Screen.RefreshType.COMPLETE);
                        if (exitCode != 0) {
                            showPlaybackProblem(exitCode, gui);
                            break;
                        }

                        // Find index of current episode and check for next
                        int currentIndex = currItems.indexOf(episodeToPlay);
                        if (currentIndex < 0 || currentIndex + 1 >= currItems.size()) break;

                        MediaItem next = currItems.get(currentIndex + 1);
                        if (!next.type().equals("Episode")) break;

                        String nextLabel = "Episode " + next.indexNumber() + " - " + next.name();
                        MessageDialogButton result = new MessageDialogBuilder()
                                .setTitle("Next Episode")
                                .setText("Play " + nextLabel + "?")
                                .addButton(MessageDialogButton.Yes)
                                .addButton(MessageDialogButton.No)
                                .build()
                                .showDialog(gui);

                        if (result != MessageDialogButton.Yes) break;
                        episodeToPlay = next;
                    }
                    continue;
                }

                // drill in
                screen.clear();
                screen.newTextGraphics().putString(0, 0, "Loading " + selected.name() + "...");
                screen.refresh();
                ItemsResponse nextItems = client.getItems(selected.id());
                if (nextItems == null || nextItems.mediaItems() == null) {
                    new MessageDialogBuilder()
                            .setTitle("Error")
                            .setText("Failed to load items. Please check your connection and try again.")
                            .addButton(MessageDialogButton.OK)
                            .build()
                            .showDialog(gui);
                    continue;
                }
                stack.push(new ScreenState(title, currItems, currentParentId));
                title = selected.name();
                currentParentId = selected.id();
                currItems = nextItems.mediaItems();
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            screen.stopScreen();
            Runtime.getRuntime().removeShutdownHook(restoreTerminalHook);
        }
    }

    private void showPlaybackProblem(int exitCode, WindowBasedTextGUI gui) {
        boolean notInstalled = exitCode == -1;
        new MessageDialogBuilder()
                .setTitle(notInstalled ? "Error" : "Playback Warning")
                .setText(notInstalled
                        ? "mpv is not installed. Install it from https://mpv.io"
                        : "mpv exited with a non-zero status (code " + exitCode + ").")
                .addButton(MessageDialogButton.OK)
                .build()
                .showDialog(gui);
    }

    public MediaItem showListScreen(String title, List<MediaItem> items, WindowBasedTextGUI gui, boolean showBackOption) throws IOException {
        Panel panel = new Panel(new BorderLayout());
        ActionListBox listBox = new ActionListBox();
        String windowTitle = items.isEmpty() ? title
                : title + " (" + items.size() + (items.size() == 1 ? " item)" : " items)");
        BasicWindow window = new BasicWindow(windowTitle);
        AtomicReference<MediaItem> selected = new AtomicReference<>();
        TextBox searchBox = new TextBox();

        rebuildList(listBox, items, "", selected, window, showBackOption);

        // Two lines, because the keys don't fit across an 80-column terminal
        String helpText = "[/] Search  [j/k] Down/Up  [g/G] Top/Bottom  [Enter] Select\n"
                + "[r] Refresh  [q] Quit" + (showBackOption ? "  [Esc] Back" : "");
        Label helpLabel = new Label(helpText);

        panel.addComponent(listBox, BorderLayout.Location.CENTER);
        panel.addComponent(helpLabel, BorderLayout.Location.BOTTOM);
        window.setComponent(panel);
        window.setHints(Collections.singletonList(Window.Hint.FULL_SCREEN));
        gui.setTheme(theme);

        window.addWindowListener(new WindowListenerAdapter() {
            @Override
            public void onInput(Window basePane, KeyStroke keyStroke, AtomicBoolean deliverEvent) {
                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'q' && !window.getFocusedInteractable().equals(searchBox)) {
                    MessageDialogButton confirm = new MessageDialogBuilder()
                            .setTitle("Quit")
                            .setText("Are you sure you want to quit?")
                            .addButton(MessageDialogButton.Yes)
                            .addButton(MessageDialogButton.No)
                            .build()
                            .showDialog(gui);
                    if (confirm == MessageDialogButton.Yes) {
                        window.close();
                        quitSelected = true;
                    }
                    deliverEvent.set(false);
                }

                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'r' && !window.getFocusedInteractable().equals(searchBox)) {
                    refreshRequested = true;
                    window.close();
                }

                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == '/') {
                    panel.removeComponent(helpLabel);
                    panel.addComponent(searchBox, BorderLayout.Location.BOTTOM);
                    searchBox.takeFocus();
                    deliverEvent.set(false);
                }
                if (keyStroke.getKeyType() == KeyType.Escape) {
                    panel.removeComponent(searchBox);
                    searchBox.setText("");
                    panel.addComponent(helpLabel, BorderLayout.Location.BOTTOM);
                    listBox.takeFocus();
                    deliverEvent.set(false);
                }
                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'j' && window.getFocusedInteractable() == listBox) {
                    int index = listBox.getSelectedIndex();
                    if (index >= 0 && index < listBox.getItemCount() - 1) {
                        listBox.setSelectedIndex(index + 1);
                    }
                    deliverEvent.set(false);
                }
                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'k' && window.getFocusedInteractable() == listBox) {
                    int index = listBox.getSelectedIndex();
                    if (index > 0) {
                        listBox.setSelectedIndex(index - 1);
                    }
                    deliverEvent.set(false);
                }
                if (keyStroke.getKeyType() == KeyType.Enter && window.getFocusedInteractable() == searchBox) {
                    if (listBox.getItemCount() > 1) {
                        listBox.setSelectedIndex(1);
                        listBox.takeFocus();
                    } else if (listBox.getItemCount() > 0 && listBox.getItemCount() < 2) {
                        listBox.setSelectedIndex(0);
                        listBox.takeFocus();
                    }
                    deliverEvent.set(false);
                }
                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'g' && window.getFocusedInteractable() == listBox && listBox.getItemCount() > 0) {
                    listBox.setSelectedIndex(0);
                    deliverEvent.set(false);
                }
                if (keyStroke.getCharacter() != null && keyStroke.getCharacter() == 'G' && window.getFocusedInteractable() == listBox && listBox.getItemCount() > 0) {
                    listBox.setSelectedIndex(listBox.getItemCount() - 1);
                    deliverEvent.set(false);
                }
            }
        });

        searchBox.setTextChangeListener((newText, byUser) -> {
            rebuildList(listBox, items, newText, selected, window, showBackOption);
        });
        gui.addWindowAndWait(window);

        return selected.get();
    }

    private void rebuildList(ActionListBox listBox, List<MediaItem> items, String filter,
                             AtomicReference<MediaItem> selected, BasicWindow window, boolean showBackOption) {
        listBox.clearItems();
        if (showBackOption) {
            listBox.addItem("...", window::close);
        }
        int matchCount = 0;
        for (MediaItem item : items) {
            String displayName;
            if (item.type().equals("Episode")) {
                displayName = "Episode " + item.indexNumber() + " - " + item.name();
            } else if (item.type().equals("Movie")) {
                displayName = item.productionYear() != null
                        ? item.name() + " (" + item.productionYear() + ")"
                        : item.name();
            } else {
                // Not directly playable, so mark it as a folder to drill into
                displayName = item.name() + " →";
            }
            // replace with isSubsequenceMatch once it's implemented for fuzzy search
            if (filter.isEmpty() || isSubsequenceMatch(filter, displayName)) {
                matchCount++;
                listBox.addItem(displayName, () -> {
                    selected.set(item);
                    window.close();
                });
            }
        }
        if (matchCount == 0) {
            String message = filter.isEmpty() ? "(No items found)" : "(No matches for \"" + filter + "\")";
            listBox.addItem(message, () -> {});
        }
    }

    private boolean isSubsequenceMatch(String search, String target) {
        search = search.toLowerCase();
        target = target.toLowerCase();
        int i = 0;
        for (char c : target.toCharArray()) {
            if (i < search.length() && c == search.toCharArray()[i]) {
                i++;
            }
        }
        return i == search.length();
    }
}
