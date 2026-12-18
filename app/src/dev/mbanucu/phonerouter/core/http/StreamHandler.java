package dev.mbanucu.phonerouter.core.http;

import java.io.IOException;
import java.io.OutputStream;

/** Writes a streaming response body on the connection after its head has been sent. */
@FunctionalInterface
public interface StreamHandler {
  void handle(OutputStream out) throws IOException;
}
