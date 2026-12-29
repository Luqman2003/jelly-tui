package artwork;

import api.JellyfinClient;
import com.googlecode.lanterna.TextColor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Fetches artwork in the background, so that moving through a list never waits for the network.
 * Ask for a picture on every draw: it's null until it's ready, and then onReady is called.
 */
public class ArtworkLoader {

    /** A picture on the server. */
    public record Ref(String itemId, String imageType, String tag, int maxWidth) {
        public static Ref poster(String itemId, String tag) {
            return new Ref(itemId, "Primary", tag, 800);
        }

        public static Ref wide(String itemId, String imageType, String tag) {
            return new Ref(itemId, imageType, tag, 1600);
        }

        public static Ref logo(String itemId, String tag) {
            return new Ref(itemId, "Logo", tag, 800);
        }

        /** Logos are see-through around the edges, which only a PNG can do. */
        private String format() {
            return imageType.equals("Logo") ? "Png" : "Jpg";
        }

        private String fileName() {
            return (itemId + "-" + imageType + "-" + tag + "-" + maxWidth).replaceAll("[^A-Za-z0-9-]", "_") + "." + format().toLowerCase();
        }
    }

    /**
     * @param fadeInto  for artwork, the color its edges fade into, or null
     * @param titleName for titles, the name to write if there's no logo, or null for artwork
     * @param colors    for titles, the colors of the page
     */
    private record Job(Ref ref, int columns, int rows, TextColor.RGB fadeInto, String titleName, Colors colors) {
        static Job artwork(Ref ref, int columns, int rows, TextColor.RGB fadeInto) {
            return new Job(ref, columns, rows, fadeInto, null, null);
        }

        static Job title(Ref logo, String name, int columns, int rows, Colors colors) {
            return new Job(logo, columns, rows, null, name, colors);
        }

        boolean isTitle() {
            return titleName != null;
        }
    }

    private static final int WORKERS = 3;
    private static final int MOST_WAITING = 12;
    private static final int MOST_PICTURES = 30;
    private static final Duration KEEP_FILES = Duration.ofDays(30);

    private final JellyfinClient client;
    private final Path folder;
    private final boolean sharp;
    private final double cellShape;
    private final Runnable onReady;
    /** Null unless the terminal needs its pictures converted. */
    private final DisplayP3 displayP3 = DisplayP3.forTerminal(System.getenv());

    // All guarded by this
    private final Deque<Job> waiting = new ArrayDeque<>();
    private final Set<Job> busy = new HashSet<>();
    private final Set<Ref> failed = new HashSet<>();
    /** Titles that can't be drawn, and have to be plain text. */
    private final Set<Job> plainTitles = new HashSet<>();
    private final Map<Ref, Colors> colors = new HashMap<>();
    private final Map<Job, Picture> pictures = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Job, Picture> eldest) {
            return size() > MOST_PICTURES;
        }
    };

    public ArtworkLoader(JellyfinClient client, Path folder, boolean sharp, double cellShape, Runnable onReady) {
        this.client = client;
        this.folder = folder;
        this.sharp = sharp;
        this.cellShape = cellShape;
        this.onReady = onReady;
        for (int i = 0; i < WORKERS; i++) startThread(this::work);
        startThread(this::deleteOldFiles);
    }

    /** Whether the terminal draws real pictures, and not color blocks. */
    public boolean isSharp() {
        return sharp;
    }

    /** How many times taller than wide a character is in this terminal. */
    public double cellShape() {
        return cellShape;
    }

    /** The picture, or null if it isn't ready or couldn't be loaded. */
    public synchronized Picture picture(Ref ref, int columns, int rows, TextColor.RGB fadeInto) {
        if (ref == null || columns < 1 || rows < 1) return null;
        Job job = Job.artwork(ref, columns, rows, fadeInto);
        Picture picture = pictures.get(job);
        if (picture == null) add(job, true);
        return picture;
    }

    /** Loads a picture that will probably be wanted soon, if there's nothing better to do. */
    public synchronized void prepare(Ref ref, int columns, int rows, TextColor.RGB fadeInto) {
        if (ref == null || columns < 1 || rows < 1) return;
        Job job = Job.artwork(ref, columns, rows, fadeInto);
        if (!pictures.containsKey(job)) add(job, false);
    }

    /** Downloads a picture that will probably be wanted soon, without drawing it. */
    public synchronized void download(Ref ref) {
        if (ref != null && !colors.containsKey(ref)) add(Job.artwork(ref, 0, 0, null), false);
    }

    /**
     * The name of a show as a picture that fits in the given space, usually without filling it. Null
     * if it isn't ready, or if it can't be drawn.
     *
     * @param logo the show's logo, or null if it has none and the name should be written instead
     */
    public synchronized Picture title(Ref logo, String name, int mostColumns, int mostRows, Colors colors) {
        Job job = Job.title(logo, name, mostColumns, mostRows, colors);
        Picture picture = pictures.get(job);
        if (picture == null && !plainTitles.contains(job)) add(job, true);
        return picture;
    }

    /** Whether a title can't be drawn, so that it has to be plain text. */
    public synchronized boolean isPlainTitle(Ref logo, String name, int mostColumns, int mostRows, Colors colors) {
        return plainTitles.contains(Job.title(logo, name, mostColumns, mostRows, colors));
    }

    /** The colors of a picture, or null if they aren't known yet. */
    public synchronized Colors colors(Ref ref) {
        if (ref == null || failed.contains(ref)) return Colors.NEUTRAL;
        Colors found = colors.get(ref);
        if (found == null) add(Job.artwork(ref, 0, 0, null), true);
        return found;
    }

    public synchronized boolean hasFailed(Ref ref) {
        return failed.contains(ref);
    }

    /** Lets pictures that couldn't be loaded be tried again. */
    public synchronized void forgetFailures() {
        // These have lettering in place of a logo that couldn't be loaded
        pictures.keySet().removeIf(job -> job.isTitle() && failed.contains(job.ref));
        plainTitles.clear();
        failed.clear();
    }

    // The newest request goes first, and old ones are dropped: they're for rows already scrolled past
    private void add(Job job, boolean now) {
        if ((!job.isTitle() && failed.contains(job.ref)) || busy.contains(job)) return;
        if (now) {
            waiting.remove(job);
            waiting.addFirst(job);
            if (waiting.size() > MOST_WAITING) waiting.removeLast();
        } else if (waiting.size() < MOST_WAITING && !waiting.contains(job)) {
            waiting.addLast(job);
        }
        notify();
    }

    private void work() {
        try {
            while (true) {
                Job job;
                synchronized (this) {
                    while (waiting.isEmpty()) wait();
                    job = waiting.removeFirst();
                    busy.add(job);
                }
                if (job.isTitle()) drawTitle(job);
                else drawArtwork(job);
                onReady.run();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void drawArtwork(Job job) throws InterruptedException {
        Picture picture = null;
        Colors found = null;
        try {
            Picture.Source source = load(job.ref);
            if (source != null) {
                if (job.columns > 0) picture = label(Picture.of(source, job.columns, job.rows, cellShape, job.fadeInto, sharp));
                found = source.colors();
            }
        } catch (IOException | RuntimeException ignored) {
            // An unreadable picture is treated like a missing one
        }
        synchronized (this) {
            busy.remove(job);
            if (found == null) {
                failed.add(job.ref);
            } else {
                colors.put(job.ref, found);
                if (picture != null) pictures.put(job, picture);
            }
        }
    }

    private void drawTitle(Job job) throws InterruptedException {
        Picture picture = null;
        boolean tryLogo;
        synchronized (this) {
            tryLogo = job.ref != null && !failed.contains(job.ref);
        }
        if (tryLogo) {
            try {
                Picture.Source source = load(job.ref);
                if (source != null) picture = label(TitleArt.logo(source, job.columns, job.rows, cellShape, job.colors.tint()));
            } catch (IOException | RuntimeException ignored) {
                // The name is written out instead
            }
        }
        boolean noLogo = picture == null;
        if (noLogo) {
            try {
                picture = label(TitleArt.lettering(job.titleName, job.columns, job.rows, cellShape, job.colors));
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // Some Java installations come without any fonts
            }
        }
        synchronized (this) {
            busy.remove(job);
            if (noLogo && job.ref != null) failed.add(job.ref);
            if (picture != null) pictures.put(job, picture);
            else plainTitles.add(job);
        }
    }

    private Picture.Source load(Ref ref) throws IOException, InterruptedException {
        Picture.Source source = read(ref);
        return source == null || displayP3 == null ? source : displayP3.convert(source);
    }

    private Picture label(Picture picture) throws IOException {
        return displayP3 == null ? picture : displayP3.label(picture);
    }

    private Picture.Source read(Ref ref) throws IOException, InterruptedException {
        Path file = folder.resolve(ref.fileName());
        // Without a tag there's no telling whether the picture has changed on the server
        if (ref.tag != null && Files.exists(file)) {
            try {
                Picture.Source saved = Picture.Source.decode(Files.readAllBytes(file));
                if (saved != null) return saved;
            } catch (IOException ignored) {
                // Damaged, so download it again
            }
        }
        byte[] data = client.getImage(ref.itemId, ref.imageType, ref.tag, ref.maxWidth, ref.format());
        if (data == null) return null;
        Picture.Source source = Picture.Source.decode(data);
        if (source != null && ref.tag != null) save(file, data);
        return source;
    }

    private void save(Path file, byte[] data) {
        try {
            Files.createDirectories(folder);
            Path partial = Files.createTempFile(folder, "new", ".part");
            Files.write(partial, data);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // It will just be downloaded again next time
        }
    }

    private void deleteOldFiles() {
        Instant oldest = Instant.now().minus(KEEP_FILES);
        if (!Files.isDirectory(folder)) return;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString();
                if ((name.endsWith(".jpg") || name.endsWith(".png") || name.endsWith(".part"))
                        && Files.getLastModifiedTime(file).toInstant().isBefore(oldest)) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Tidying up can wait until next time
        }
    }

    private static void startThread(Runnable task) {
        Thread thread = new Thread(task, "artwork");
        thread.setDaemon(true);
        thread.start();
    }
}
