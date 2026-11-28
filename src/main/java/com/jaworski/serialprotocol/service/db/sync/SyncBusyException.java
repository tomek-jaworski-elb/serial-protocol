package com.jaworski.serialprotocol.service.db.sync;

/** Another synchronisation operation holds the {@link SyncLock}: nothing is wrong with the file, so an upload is kept. */
public class SyncBusyException extends SyncRefusedException {

  public SyncBusyException(String message) {
    super(message);
  }
}
