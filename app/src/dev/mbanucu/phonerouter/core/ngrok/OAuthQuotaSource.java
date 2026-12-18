package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;

/**
 * OAuth quota source stub. The SPI and fallback order are in place, but the interactive OAuth flow
 * is not implemented yet; this source fails closed as not configured so AUTO falls through to the
 * scoped PAT and local counting without using dashboard cookies.
 */
public final class OAuthQuotaSource implements QuotaSource {
  @Override
  public Kind kind() {
    return Kind.OAUTH;
  }

  @Override
  public boolean configured() {
    return false;
  }

  @Override
  public QuotaReading read() throws IOException {
    throw new IOException("ngrok MCP OAuth flow is not configured");
  }
}
