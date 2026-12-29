package artwork;

import java.util.Map;

/** How pictures reach the terminal. */
public enum ImageProtocol {
    /** The kitty graphics protocol: kitty and Ghostty. */
    KITTY,
    /** iTerm2's inline images: iTerm2 and WezTerm. */
    ITERM,
    /** Two colors in every character, for any other terminal with full color. */
    BLOCKS,
    /** Text only. */
    OFF;

    /**
     * Picks one from the environment. JELLY_TUI_IMAGES=kitty, iterm, blocks or off overrides it.
     */
    public static ImageProtocol detect(Map<String, String> env) {
        String choice = env.getOrDefault("JELLY_TUI_IMAGES", "").trim();
        for (ImageProtocol protocol : values()) {
            if (protocol.name().equalsIgnoreCase(choice)) return protocol;
        }

        String term = env.getOrDefault("TERM", "");
        String program = env.getOrDefault("TERM_PROGRAM", "");
        String colors = env.getOrDefault("COLORTERM", "");
        boolean fullColor = colors.equals("truecolor") || colors.equals("24bit");

        // tmux, Zellij and screen drop the image codes, whatever terminal they run in
        if (env.containsKey("TMUX") || env.containsKey("ZELLIJ") || term.startsWith("screen") || term.startsWith("tmux")) {
            return fullColor ? BLOCKS : OFF;
        }
        if (program.equals("ghostty") || term.contains("ghostty") || term.contains("kitty")) return KITTY;
        if (program.equals("iTerm.app") || program.equals("WezTerm")) return ITERM;
        return fullColor ? BLOCKS : OFF;
    }

    /** Whether the terminal draws the picture itself, on top of the text. */
    public boolean isSharp() {
        return this == KITTY || this == ITERM;
    }
}
