package player;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public class MpvLauncher {

    /** What mpv is asked to keep us up to date on. The position comes last, so that the rest is known by then. */
    private static final String[] PROPERTIES = {"duration", "pause", "time-pos"};

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * Plays a video and waits until mpv is closed.
     *
     * @param header     an HTTP header to request the video with, which is kept private
     * @param startAt    where to start, in seconds, or null to leave it to mpv
     * @param onPosition called on another thread, many times a second, with where mpv is
     * @return mpv's exit code, or -1 if mpv could not be started
     */
    public int play(String streamUrl, String header, String title, Double startAt, Consumer<Position> onPosition) throws InterruptedException {
        List<String> command = new ArrayList<>(List.of("mpv", "--title=" + title));
        if (startAt != null) {
            command.add(String.format(Locale.ROOT, "--start=%.3f", startAt));
            // mpv may remember a place of its own, which would win from the one above
            command.add("--resume-playback=no");
        }

        // Only this user can open the folder: whoever can reach the socket controls mpv, and the header holds the access token
        Path folder = null;
        Path socket = null;
        Path options = null;
        try {
            folder = Files.createTempDirectory("jelly-tui");
            socket = folder.resolve("mpv");
            command.add("--input-ipc-server=" + socket);
            options = folder.resolve("options");
            // For when jelly-tui is closed while a video plays. Java starts with the last one.
            for (Path path : List.of(folder, socket, options)) path.toFile().deleteOnExit();
            // The number is mpv's way of quoting: how many bytes follow
            Files.writeString(options, "http-header-fields-append=%" + header.getBytes(StandardCharsets.UTF_8).length + "%" + header + "\n");
            command.add("--include=" + options);
        } catch (IOException e) {
            // Try anyway, without the position or the header. Not every server asks for one.
        }
        command.add(streamUrl);

        try {
            Process process = new ProcessBuilder(command).inheritIO().start();
            Thread follower = socket == null ? null : follow(process, socket, onPosition);
            int exitCode = process.waitFor();
            // The last position may still be on its way
            if (follower != null) follower.join(2000);
            return exitCode;
        } catch (IOException e) {
            System.err.println("Error: mpv is not installed or not found in PATH.");
            System.err.println("Install mpv to play media: https://mpv.io/installation/");
            return -1;
        } finally {
            delete(socket);
            delete(options);
            delete(folder);
        }
    }

    private Thread follow(Process process, Path socket, Consumer<Position> onPosition) {
        Thread thread = new Thread(() -> {
            try (SocketChannel channel = connect(process, socket)) {
                if (channel != null) readPositions(channel, onPosition);
            } catch (IOException | RuntimeException e) {
                // mpv was closed, or this one can't be followed. Either way, there's nothing more to learn.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "mpv-position");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /** Waits for mpv to open its socket. Returns null if it closes without doing so. */
    private static SocketChannel connect(Process process, Path socket) throws InterruptedException {
        while (process.isAlive()) {
            try {
                return SocketChannel.open(UnixDomainSocketAddress.of(socket));
            } catch (IOException e) {
                Thread.sleep(50);
            }
        }
        return null;
    }

    private void readPositions(SocketChannel channel, Consumer<Position> onPosition) throws IOException {
        for (int i = 0; i < PROPERTIES.length; i++) {
            String request = "{\"command\":[\"observe_property\"," + (i + 1) + ",\"" + PROPERTIES[i] + "\"]}\n";
            ByteBuffer bytes = ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) channel.write(bytes);
        }

        double length = 0;
        boolean paused = false;
        Double seconds = null;
        BufferedReader lines = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8));
        for (String line = lines.readLine(); line != null; line = lines.readLine()) {
            JsonNode message = mapper.readTree(line);
            if (!"property-change".equals(message.path("event").asText())) continue;
            JsonNode value = message.path("data");
            // Values go missing while a video loads or closes. What was known before still counts.
            switch (message.path("name").asText()) {
                case "duration" -> { if (value.isNumber()) length = value.asDouble(); }
                case "pause" -> { if (value.isBoolean()) paused = value.asBoolean(); }
                case "time-pos" -> { if (value.isNumber()) seconds = Math.max(0, value.asDouble()); }
                default -> { continue; }
            }
            if (seconds != null) onPosition.accept(new Position(seconds, length, paused));
        }
    }

    private static void delete(Path path) {
        try {
            if (path != null) Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // The system clears temporary files by itself
        }
    }
}
