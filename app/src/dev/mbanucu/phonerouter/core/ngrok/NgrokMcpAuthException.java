package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;

/** The ngrok MCP server rejected the bearer token; OAuth callers may refresh once and retry. */
public final class NgrokMcpAuthException extends IOException {
  public NgrokMcpAuthException(String message) {
    super(message);
  }
}
