package com.jaworski.serialprotocol.service.db.sync;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * One synchronisation operation at a time: the import report and apply, export, restore and
 * backups all read, rewrite or snapshot the same tables and the same backup directory, and each
 * holds a full copy of them in memory or on disk. A second caller is refused at once
 * rather than queued, because the first may run for minutes. Reentrant, so a restore may write
 * its own backup under the lock it already holds.
 */
@Component
public class SyncLock {

  private final ReentrantLock lock = new ReentrantLock();

  /** Held until closed; refuses with a message for the user when another operation is running. */
  public Held acquire() {
    if (!lock.tryLock()) {
      throw new SyncBusyException("Another synchronisation operation (import, export, restore or backup) is "
          + "running; try again when it has finished.");
    }
    return lock::unlock;
  }

  /** Closing releases the lock; no checked exception. */
  public interface Held extends AutoCloseable {
    @Override
    void close();
  }
}
