package dev.mbanucu.phonerouter.core.http;

import java.io.IOException;

/** Serves a connection after the HTTP upgrade switched protocols to WebSocket. */
public interface WebSocketHandler {
  void handle(WebSocketConnection connection) throws IOException;
}
