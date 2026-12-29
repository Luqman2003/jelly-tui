package player;

/**
 * Where mpv is in a video.
 *
 * @param length the length of the video in seconds, or 0 if mpv doesn't know it
 */
public record Position(double seconds, double length, boolean paused) {}
