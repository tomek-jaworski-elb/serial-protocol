package com.jaworski.serialprotocol.service.db.sync;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A byte allowance that several streams draw on: every byte read through {@link #wrap} (or
 * declared with {@link #consume}) is subtracted, and the first byte over the limit refuses the
 * file. Counts what is really read, never what a ZIP header or Content-Length announces.
 */
final class SyncByteBudget {

  private final String refusal;
  private long remaining;

  SyncByteBudget(long limit, String refusal) {
    this.remaining = limit;
    this.refusal = refusal;
  }

  void consume(long bytes) {
    remaining -= bytes;
    if (remaining < 0) {
      throw new SyncRefusedException(refusal);
    }
  }

  InputStream wrap(InputStream in) {
    return new FilterInputStream(in) {
      @Override
      public int read() throws IOException {
        int b = super.read();
        if (b >= 0) {
          consume(1);
        }
        return b;
      }

      @Override
      public int read(byte[] buffer, int off, int len) throws IOException {
        int n = super.read(buffer, off, len);
        if (n > 0) {
          consume(n);
        }
        return n;
      }
    };
  }
}
