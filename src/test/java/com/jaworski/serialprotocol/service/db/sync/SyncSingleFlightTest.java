package com.jaworski.serialprotocol.service.db.sync;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Import apply, restore and backups run one at a time; the second caller is refused, not queued. */
class SyncSingleFlightTest {

  private final SyncLock lock = new SyncLock();

  @Test
  void aSecondOperationIsRefusedWhileTheFirstRunsAndAllowedAfterwards() throws Exception {
    ExecutorService other = Executors.newSingleThreadExecutor();
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    other.submit(() -> {
      try (SyncLock.Held ignored = lock.acquire()) {
        held.countDown();
        release.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return null;
    });
    assertThat(held.await(5, java.util.concurrent.TimeUnit.SECONDS)).as("holder got the lock").isTrue();

    assertThatThrownBy(lock::acquire).isInstanceOf(SyncRefusedException.class)
        .hasMessageContaining("Another synchronisation operation");

    release.countDown();
    other.shutdown();
    assertThat(other.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    try (SyncLock.Held ignored = lock.acquire()) {
      assertThat(ignored).isNotNull();
    }
  }

  @Test
  void theHolderMayTakeTheLockAgainSoARestoreCanWriteItsOwnBackup() {
    try (SyncLock.Held outer = lock.acquire(); SyncLock.Held inner = lock.acquire()) {
      assertThat(outer).isNotNull();
      assertThat(inner).isNotNull();
    }
  }
}
