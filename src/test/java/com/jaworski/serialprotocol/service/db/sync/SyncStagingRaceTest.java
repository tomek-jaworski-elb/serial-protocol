package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.configuration.SyncProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An upload that is still being written is never purged, and its reserved room counts against the total. */
class SyncStagingRaceTest {

  @TempDir
  Path work;

  private SyncProperties properties;
  private SyncStaging staging;

  @BeforeEach
  void setUp() {
    properties = new SyncProperties();
    properties.setWorkDir(work);
    properties.setMaxFileSize(DataSize.ofBytes(1000));
    properties.setMaxStagedTotal(DataSize.ofBytes(1500));
    properties.setWorkTtl(Duration.ZERO); // everything on disk is already "expired"
    staging = new SyncStaging(properties, Clock.systemUTC());
  }

  /** Ten bytes, then blocks until released: an upload the client has not finished. */
  private static final class Gated extends InputStream {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    private int sent;

    @Override
    public int read() throws IOException {
      if (sent < 10) {
        sent++;
        started.countDown();
        return 1;
      }
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return -1;
    }
  }

  @Test
  void purgeExpiredLeavesAnUploadThatIsStillBeingWritten() throws Exception {
    Gated body = new Gated();
    CompletableFuture<SyncStaging.Staged> upload = CompletableFuture.supplyAsync(() -> {
      try {
        return staging.stage(body, "slow.sync", "tester");
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    });
    assertThat(body.started.await(10, TimeUnit.SECONDS)).isTrue();
    Thread.sleep(20); // the directory is now older than the zero ttl

    assertThat(staging.purgeExpired()).isZero();

    body.release.countDown();
    SyncStaging.Staged staged = upload.get(10, TimeUnit.SECONDS);
    assertThat(Files.size(staged.file())).isEqualTo(10);
    assertThat(staging.purgeExpired()).as("once finished it is an ordinary expired upload").isEqualTo(1);
  }

  @Test
  void theRoomAnUploadInFlightMayStillFillCountsAgainstTheTotal() throws Exception {
    Gated body = new Gated();
    CompletableFuture<SyncStaging.Staged> first = CompletableFuture.supplyAsync(() -> {
      try {
        return staging.stage(body, "first.sync", "tester");
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    });
    assertThat(body.started.await(10, TimeUnit.SECONDS)).isTrue();
    properties.setWorkTtl(Duration.ofHours(1)); // nothing is purged: only the reservation can limit the second

    // 1000 of the 1500 bytes are reserved by the first upload, so only 500 remain for the second.
    assertThatThrownBy(() -> staging.stage(new ByteArrayInputStream(new byte[600]), "second.sync", "tester"))
        .isInstanceOf(SyncRefusedException.class);
    assertThat(staging.stage(new ByteArrayInputStream(new byte[400]), "third.sync", "tester").file()).exists();

    body.release.countDown();
    first.get(10, TimeUnit.SECONDS);
  }
}
