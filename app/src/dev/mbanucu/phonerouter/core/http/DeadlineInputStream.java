package dev.mbanucu.phonerouter.core.http;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;

/** InputStream that fails a request once its absolute read deadline passes. */
final class DeadlineInputStream extends FilterInputStream {
  private volatile long deadlineNanos;

  DeadlineInputStream(InputStream in, long deadlineNanos) {
    super(in);
    this.deadlineNanos = deadlineNanos;
  }

  void clearDeadline() {
    deadlineNanos = Long.MAX_VALUE;
  }

  @Override
  public int read() throws IOException {
    requireBeforeDeadline();
    return super.read();
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    requireBeforeDeadline();
    return super.read(buffer, offset, length);
  }

  private void requireBeforeDeadline() throws SocketTimeoutException {
    if (System.nanoTime() - deadlineNanos > 0) {
      throw new SocketTimeoutException("request deadline exceeded");
    }
  }
}
