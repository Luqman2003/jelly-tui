package player;

import api.JellyfinClient;
import api.dto.MediaItem;
import api.dto.PlaybackReport;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Keeps the server up to date while one video plays, so that it knows what has been watched and
 * where to continue. The server decides when a video counts as watched: near the end, usually.
 */
public class PlaybackReporter {

    private static final int SECONDS_BETWEEN_REPORTS = 10;
    private static final int MOST_SECONDS_TO_FINISH = 15;
    private static final double WATCHED = 0.9;
    private static final long TICKS_PER_SECOND = 10_000_000L;

    private final JellyfinClient client;
    private final MediaItem item;
    private final String sessionId = UUID.randomUUID().toString().replace("-", "");
    // One thread, so that reports arrive in order and never hold up playback
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "playback-reports");
        thread.setDaemon(true);
        return thread;
    });
    /** Saves the place when jelly-tui itself is closed while a video plays. */
    private final Thread saveOnExit = new Thread(this::finish);

    // The worker only reads these two, and never locks: finish() holds the lock while it waits for the worker
    private volatile Position latest;
    private volatile boolean finished = false;
    private boolean started = false;
    private boolean saved = true;

    public PlaybackReporter(JellyfinClient client, MediaItem item) {
        this.client = client;
        this.item = item;
        Runtime.getRuntime().addShutdownHook(saveOnExit);
    }

    public synchronized void update(Position position) {
        if (finished) return;
        boolean pauseChanged = latest != null && latest.paused() != position.paused();
        latest = position;
        // Without a length, the server marks a video as watched on the first report, however short
        if (!serverKnowsLength()) return;
        if (!started) {
            started = true;
            worker.execute(this::reportStart);
            worker.scheduleWithFixedDelay(this::reportProgress, SECONDS_BETWEEN_REPORTS, SECONDS_BETWEEN_REPORTS, TimeUnit.SECONDS);
        } else if (pauseChanged) {
            worker.execute(this::reportProgress);
        }
    }

    /** Whether anything was played, so that what the server knows may have changed. */
    public boolean hasPlayed() {
        return latest != null;
    }

    /** Saves the final position. Returns false if the server couldn't be told. */
    public synchronized boolean finish() {
        if (finished) return saved;
        finished = true;
        try {
            Runtime.getRuntime().removeShutdownHook(saveOnExit);
        } catch (IllegalStateException e) {
            // Already closing
        }
        // A video that never started has no position, and must not touch the one that's saved
        Position end = latest;
        boolean worthReporting = end != null && (serverKnowsLength() || (end.length() > 0 && end.seconds() >= end.length() * WATCHED));
        if (worthReporting) {
            boolean startFirst = !started;
            Future<Boolean> stopped = worker.submit(() -> {
                if (startFirst) client.reportPlayback("", report(end, true));
                return client.reportPlayback("/Stopped", report(end, false)) || client.reportPlayback("/Stopped", report(end, false));
            });
            try {
                saved = stopped.get(MOST_SECONDS_TO_FINISH, TimeUnit.SECONDS);
            } catch (ExecutionException | TimeoutException e) {
                saved = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                saved = false;
            }
        }
        worker.shutdownNow();
        return saved;
    }

    private void reportStart() {
        send("");
    }

    private void reportProgress() {
        // finish() sends a newer position, so this one isn't needed anymore
        if (!finished) send("/Progress");
    }

    private void send(String stage) {
        try {
            client.reportPlayback(stage, report(latest, true));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private PlaybackReport report(Position position, boolean playing) {
        return new PlaybackReport(item.id(), sessionId, Math.round(position.seconds() * TICKS_PER_SECOND),
                playing ? position.paused() : null, playing ? true : null, playing ? "DirectPlay" : null);
    }

    private boolean serverKnowsLength() {
        return item.runTimeTicks() != null && item.runTimeTicks() > 0;
    }
}
