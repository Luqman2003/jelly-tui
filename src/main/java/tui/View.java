package tui;

import com.googlecode.lanterna.TextColor;

/** Something that fills the window, and that a dialog can go on top of. */
interface View {

    void draw(Canvas c);

    /** The color to fill the window with before drawing. */
    TextColor background();
}
