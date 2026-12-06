package com.jaworski.serialprotocol.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.MediaType;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.Locale;
import java.util.Optional;

/**
 * Optional external chart map ({@code chart.map.file}, env {@code CHART_MAP_FILE}). Unset or blank means the bundled map.
 * A set file is checked once, at binding time, and a bad one stops the start-up: JPEG or PNG by content, exactly
 * {@value #MAP_WIDTH} x {@value #MAP_HEIGHT} (header only, no decode).
 */
@Slf4j
@ConfigurationProperties(prefix = "chart.map")
public final class ChartMapProperties {

    /** Must equal MAP_WIDTH / MAP_HEIGHT in static/js/common/map-image.js (a test compares them). */
    public static final int MAP_WIDTH = 2666;
    public static final int MAP_HEIGHT = 4000;

    private static final String REMEDY = "fix the file or unset chart.map.file (CHART_MAP_FILE)";

    private final Path path;
    private final MediaType mediaType;
    /** mtime and size of the file as validated at start-up; a file that differs is not served. */
    private final long lastModifiedMillis;
    private final long size;

    public ChartMapProperties(String file) {
        if (file == null || file.isBlank()) {
            path = null;
            mediaType = null;
            lastModifiedMillis = 0;
            size = 0;
            return;
        }
        try {
            path = Path.of(file.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Chart map '" + file + "' is rejected: it is not a valid path (" + e.getReason()
                    + "); " + REMEDY, e);
        }
        mediaType = validate(path);
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            lastModifiedMillis = attributes.lastModifiedTime().toMillis();
            size = attributes.size();
        } catch (IOException e) {
            throw fail(path, "its attributes cannot be read (" + e.getMessage() + ")");
        }
    }

    /** The external map, empty when the bundled one is used. */
    public Optional<Path> file() {
        return Optional.ofNullable(path);
    }

    /** Media type sniffed from the file's content at start-up; null when there is no external map. */
    public MediaType mediaType() {
        return mediaType;
    }

    /**
     * True while the file is still the one validated at start-up (same mtime and size, still readable). A replaced
     * file is never served unchecked: it could have another size or format and misplace every ship.
     */
    public boolean isUnchangedSinceStartUp() {
        if (path == null) {
            return false;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            return attributes.isRegularFile() && Files.isReadable(path)
                    && attributes.lastModifiedTime().toMillis() == lastModifiedMillis && attributes.size() == size;
        } catch (IOException e) {
            return false;
        }
    }

    /** Page URL of the external map, versioned by the validated mtime so a new file after a restart is not taken from the browser cache; null if none. */
    public String imageUrl() {
        return path == null ? null : "/map-image?v=" + lastModifiedMillis;
    }

    /** mtime of the validated file. */
    public long lastModifiedMillis() {
        return lastModifiedMillis;
    }

    /** Size in bytes of the validated file. */
    public long size() {
        return size;
    }

    private static MediaType validate(Path p) {
        if (!Files.isRegularFile(p) || !Files.isReadable(p)) {
            throw fail(p, "it is not a readable regular file");
        }
        MediaType type;
        ImageReader reader = null;
        try (ImageInputStream in = ImageIO.createImageInputStream(p.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw fail(p, "it is not an image ImageIO recognises; convert it to JPEG or PNG");
            }
            reader = readers.next();
            String format = reader.getFormatName().toLowerCase(Locale.ROOT);
            type = switch (format) {
                case "jpeg", "jpg" -> MediaType.IMAGE_JPEG;
                case "png" -> MediaType.IMAGE_PNG;
                default -> throw fail(p, "its format is " + format + ", only JPEG and PNG are accepted; convert it to JPEG or PNG");
            };
            reader.setInput(in, true, true);
            int w = reader.getWidth(0);
            int h = reader.getHeight(0);
            if (w != MAP_WIDTH || h != MAP_HEIGHT) {
                throw fail(p, "its size is " + w + "x" + h + ", it must be exactly " + MAP_WIDTH + "x" + MAP_HEIGHT);
            }
            log.info("External chart map {} ({}x{}, {})", p, w, h, format);
        } catch (ChartMapException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw fail(p, "it cannot be read as an image (" + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()) + ")");
        } finally {
            if (reader != null) {
                reader.dispose();
            }
        }
        return type;
    }

    private static ChartMapException fail(Path p, String reason) {
        return new ChartMapException("Chart map " + p + " is rejected: " + reason + "; " + REMEDY);
    }

    /** Internal marker so the catch-all around ImageIO does not re-wrap our own messages. */
    private static final class ChartMapException extends IllegalArgumentException {
        ChartMapException(String message) {
            super(message);
        }
    }
}
