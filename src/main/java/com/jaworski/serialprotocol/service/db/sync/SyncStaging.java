package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.configuration.SyncProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Keeps an uploaded sync file on disk between the report and the apply step.
 *
 * <p>A file can be gigabytes, so it is never held in the session. Each upload gets a random
 * token and its own directory under {@code sync.work-dir}; the token is the only handle the
 * browser gets back, and it only works for the user who uploaded the file. Directories older than
 * {@code sync.work-ttl} are purged on the next upload, and {@link #discard} removes one as soon as
 * it is applied or refused. At most {@code sync.max-staged} uploads wait at once and together they
 * take at most {@code sync.max-staged-total} on disk; a further upload is refused until one is gone.
 * The same directory holds the {@link #scratch} files an export is spooled through.</p>
 */
@Service
public class SyncStaging {

  private static final Logger LOG = LoggerFactory.getLogger(SyncStaging.class);
  private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{32}");
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String SCRATCH_SUFFIX = ".part";
  /** Names the uploading user inside the token directory; {@link #safeName} never yields a leading dot, so no upload can collide with it. */
  private static final String OWNER_FILE = ".owner";
  private static final int MAX_NAME_LENGTH = 100;

  /** One staged upload. */
  public record Staged(String token, Path file, String originalName, Instant uploadedAt) {
  }

  private final SyncProperties properties;
  private final Clock clock;
  /** Uploads still being written: token to the bytes reserved for it; guarded by {@code this}. */
  private final Map<String, Long> inFlight = new HashMap<>();

  public SyncStaging(SyncProperties properties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Stages a request body by copying it to disk, so a gigabyte file is never held in memory.
   * Reads at most {@code sync.max-file-size} bytes, and no more than the room the uploads already
   * waiting leave under {@code sync.max-staged-total} (counted as they arrive, whatever the client
   * announced) and refuses beyond; nothing is left behind when the copy fails or is refused. An upload
   * still being written reserves its whole allowance under the lock, so concurrent uploads cannot
   * together exceed the total, and {@link #purgeExpired} never touches it.
   *
   * @param owner the user who uploads; only that user can find the file again
   */
  public Staged stage(InputStream in, String originalName, String owner) throws IOException {
    String name = safeName(originalName);
    Path dir;
    long allowed;
    String token = token();
    synchronized (this) { // the count and the free room are read and the directory claimed in one step
      purgeExpired();
      List<Path> waiting = stagedDirs();
      if (waiting.size() >= properties.getMaxStaged()) {
        throw new SyncRefusedException("Too many uploaded files are waiting (" + waiting.size()
            + "); apply or discard one first.");
      }
      long used = 0;
      for (Path waitingDir : waiting) {
        Long reserved = inFlight.get(waitingDir.getFileName().toString());
        used += reserved != null ? reserved : sizeOf(waitingDir);
      }
      allowed = Math.min(properties.getMaxFileSize().toBytes(), properties.getMaxStagedTotal().toBytes() - used);
      if (allowed <= 0) {
        throw new SyncRefusedException("The uploaded files already waiting fill the space reserved for them; "
            + "apply or discard one first.");
      }
      dir = Files.createDirectories(properties.getWorkDir().resolve(token));
      inFlight.put(token, allowed);
    }
    SyncByteBudget budget = new SyncByteBudget(allowed,
        "The sync file is larger than the allowed "
            + (allowed >= SyncLimits.MB ? allowed / SyncLimits.MB + " MB" : allowed / 1024 + " KB") + ".");
    Path file = dir.resolve(name);
    try {
      Files.writeString(dir.resolve(OWNER_FILE), owner);
      Files.copy(budget.wrap(in), file, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException | RuntimeException e) {
      deleteTree(dir);
      throw e;
    } finally {
      synchronized (this) {
        inFlight.remove(token);
      }
    }
    return new Staged(token, file, name, Instant.now(clock));
  }

  private List<Path> stagedDirs() throws IOException {
    Path work = properties.getWorkDir();
    if (!Files.isDirectory(work)) {
      return List.of();
    }
    try (Stream<Path> entries = Files.list(work)) {
      return entries.filter(entry -> Files.isDirectory(entry) && TOKEN.matcher(entry.getFileName().toString()).matches())
          .toList();
    }
  }

  private static long sizeOf(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      long total = 0;
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        total += Files.size(file);
      }
      return total;
    }
  }

  /**
   * An empty scratch file under the work directory for a short-lived intermediate (the export
   * is written here before it is streamed). The caller deletes it; one that outlives
   * {@code sync.work-ttl} is removed by {@link #purgeExpired}.
   */
  public Path scratch(String prefix) throws IOException {
    purgeExpired();
    Path work = Files.createDirectories(properties.getWorkDir());
    return Files.createTempFile(work, prefix, SCRATCH_SUFFIX);
  }

  private static String token() {
    byte[] bytes = new byte[16];
    RANDOM.nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  /**
   * The staged file for a token, empty when the token is malformed, unknown, already purged or
   * belongs to another user (indistinguishable from an unknown one, so a token cannot be probed).
   */
  public Optional<Staged> find(String token, String owner) {
    if (token == null || !TOKEN.matcher(token).matches()) {
      return Optional.empty();
    }
    Path dir = properties.getWorkDir().resolve(token);
    if (!Files.isDirectory(dir)) {
      return Optional.empty();
    }
    try {
      if (!Objects.equals(Files.readString(dir.resolve(OWNER_FILE)), owner)) {
        return Optional.empty();
      }
    } catch (NoSuchFileException e) {
      return Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    try (Stream<Path> files = Files.list(dir)) {
      return files.filter(file -> Files.isRegularFile(file) && !file.getFileName().toString().equals(OWNER_FILE))
          .findFirst().map(file -> new Staged(token, file, file.getFileName().toString(), modified(dir)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Removes the upload's directory; the caller has already established who owns it. */
  public void discard(String token) {
    if (token != null && TOKEN.matcher(token).matches()) {
      deleteTree(properties.getWorkDir().resolve(token));
    }
  }

  /** @return how many stale uploads were removed */
  public synchronized int purgeExpired() throws IOException {
    Path work = properties.getWorkDir();
    if (!Files.isDirectory(work)) {
      return 0;
    }
    Instant cutoff = Instant.now(clock).minus(properties.getWorkTtl());
    int purged = 0;
    try (Stream<Path> entries = Files.list(work)) {
      for (Path entry : entries.toList()) {
        String name = entry.getFileName().toString();
        boolean staged = Files.isDirectory(entry) && TOKEN.matcher(name).matches();
        boolean scratch = Files.isRegularFile(entry) && name.endsWith(SCRATCH_SUFFIX);
        if ((staged || scratch) && !inFlight.containsKey(name) && modified(entry).isBefore(cutoff)) {
          deleteTree(entry);
          purged++;
        }
      }
    }
    return purged;
  }

  private static Instant modified(Path dir) {
    try {
      return Files.getLastModifiedTime(dir).toInstant();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void deleteTree(Path dir) {
    try (Stream<Path> walk = Files.walk(dir)) {
      for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    } catch (IOException e) {
      LOG.warn("Could not remove staged upload {}", dir, e);
    }
  }

  /** A file name that is safe on any file system; never throws, so a bad name cannot fail after the directory exists. */
  static String safeName(String originalName) {
    String name = originalName == null ? "" : originalName;
    name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
        .replaceAll("[^A-Za-z0-9._-]", "_");
    if (name.length() > MAX_NAME_LENGTH) {
      name = name.substring(name.length() - MAX_NAME_LENGTH);
    }
    return name.isBlank() || name.startsWith(".") ? "upload.zip" : name;
  }
}
