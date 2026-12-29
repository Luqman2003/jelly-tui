package api;

/** A Jellyfin server that answered. */
public record Server(String url, String name, String version) {}
