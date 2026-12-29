# jelly-tui

A lightweight terminal UI for browsing and playing media from a [Jellyfin](https://jellyfin.org/) server. Inspired by [ani-cli](https://github.com/pystardust/ani-cli).

## Features

- Browse your Jellyfin libraries, series, and seasons from the terminal
- Posters, episode stills and summaries beside your lists, with colors taken from the artwork
- A title page for every show, with its own logo, which starts at the episode you're up to
- Play episodes directly via [mpv](https://mpv.io/)
- Watch progress is shared with your other Jellyfin apps: start here and finish there, or the other way around
- Fuzzy search with `/` to quickly find media
- Auto-play next episode after playback ends
- Keyboard-driven navigation with a help bar showing available keybindings
- Session persistence — credentials are saved locally so you only log in once
- Password input is masked during login

## Install

### Homebrew (macOS)

```bash
brew tap Luqman2003/jelly-tui
brew install jelly-tui
```

### Build from source

Requires Java 21+.

```bash
mvn package
java -jar target/jelly-tui-1.0.0.jar
```

## Requirements

- [mpv](https://mpv.io/installation/) (for media playback)
- A running Jellyfin server

## Usage

```bash
jelly-tui
```

On first run, you'll be asked for your server's address, username and password. A short address such as `jellyfin.example.com` or `192.168.1.5` is enough: jelly-tui looks for the server there and shows its name when it's found.

Your login (but not your password) is saved to `~/.config/jelly-tui/config.json` for future sessions. To switch to another server or user, delete that file.

## Artwork

How artwork is drawn depends on your terminal:

| Terminal                       | Artwork                                          |
|--------------------------------|--------------------------------------------------|
| Ghostty, kitty, iTerm2, WezTerm | Pictures                                         |
| Others with full color, tmux, Zellij | Color blocks, with two colors in every character |
| The rest                       | Text only                                        |

To choose for yourself, set `JELLY_TUI_IMAGES` to `kitty`, `iterm`, `blocks` or `off`.

Shows without a logo on your server get their name in large lettering instead. With color blocks or text only, names are plain text.

iTerm2 may ask before it shows the first picture. Tick "Remember my choice" so that it doesn't ask again.

The panel beside the list needs a window at least 78 columns wide. Downloaded artwork is kept in `~/.cache/jelly-tui` for 30 days.

## Keybindings

| Key                 | Action                                         |
|---------------------|------------------------------------------------|
| `j` / `k`, `↓` / `↑` | Move down / up                                 |
| `g` / `G`           | Go to the top / bottom                         |
| `h` / `l`, `←` / `→` | Previous / next season, on a show's page       |
| `Enter`             | Open or play                                   |
| `/`                 | Search                                         |
| `Esc`               | Clear the search, or go back                   |
| `r`                 | Refresh                                        |
| `q`                 | Quit                                           |
