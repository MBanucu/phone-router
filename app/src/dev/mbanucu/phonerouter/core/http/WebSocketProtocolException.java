package dev.mbanucu.phonerouter.core.http;

import java.io.IOException;

/** A WebSocket protocol violation that closes the connection with a status code. */
public final class WebSocketProtocolException extends IOException {
  private final int statusCode;

  public WebSocketProtocolException(int statusCode, String message) {
    super(message);
    this.statusCode = statusCode;
  }

  public int statusCode() {
    return statusCode;
  }
}
