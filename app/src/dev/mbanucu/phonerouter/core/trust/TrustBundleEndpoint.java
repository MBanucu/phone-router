package dev.mbanucu.phonerouter.core.trust;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Serves the pre-signed public trust bundle from app-private storage without a bearer token. */
public final class TrustBundleEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_trust/bundle";
  public static final int MAX_ENVELOPE_BYTES = 64 * 1024;
  public static final String APP_PRIVATE_RELATIVE_PATH = "trust/bundle.json";
  private static final String MEDIA_TYPE = "application/json";
  private static final String CACHE_CONTROL = "no-cache";

  private final Path bundleFile;

  public TrustBundleEndpoint(Path bundleFile) {
    this.bundleFile = Objects.requireNonNull(bundleFile, "bundleFile");
  }

  private TrustBundleEndpoint() {
    this.bundleFile = null;
  }

  /** Endpoint with no configured bundle file; every bundle request fails closed with 404. */
  public static TrustBundleEndpoint unconfigured() {
    return new TrustBundleEndpoint();
  }

  @Override
  public Response handle(Request request) {
    if (!PATH.equals(request.path())) {
      return Response.text(404, "Not Found");
    }
    if (!"GET".equals(request.method()) && !"HEAD".equals(request.method())) {
      return Response.methodNotAllowed("GET, HEAD");
    }
    byte[] bundle = readBundle();
    if (bundle == null) {
      return Response.text(404, "Not Found");
    }
    String etag = "\"" + sha256Hex(bundle) + "\"";
    if (matchesIfNoneMatch(request.header("If-None-Match"), etag)) {
      return new Response(304, cacheHeaders(etag), new byte[0]);
    }
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", MEDIA_TYPE);
    headers.putAll(cacheHeaders(etag));
    byte[] body = "HEAD".equals(request.method()) ? new byte[0] : bundle;
    return new Response(200, headers, body);
  }

  private static Map<String, String> cacheHeaders(String etag) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Cache-Control", CACHE_CONTROL);
    headers.put("ETag", etag);
    return headers;
  }

  private byte[] readBundle() {
    if (bundleFile == null) {
      return null;
    }
    try {
      if (!Files.isRegularFile(bundleFile, LinkOption.NOFOLLOW_LINKS)) {
        return null;
      }
      byte[] bytes = readBounded(bundleFile);
      if (bytes == null || bytes.length == 0 || !PublicBundleValidator.accepts(bytes)) {
        return null;
      }
      return bytes;
    } catch (IOException | RuntimeException error) {
      // Fail closed without logging bundle contents or private-key material.
      return null;
    }
  }

  private static byte[] readBounded(Path file) throws IOException {
    try (InputStream input = Files.newInputStream(file)) {
      byte[] buffer = new byte[MAX_ENVELOPE_BYTES + 1];
      int total = 0;
      while (total < buffer.length) {
        int read = input.read(buffer, total, buffer.length - total);
        if (read < 0) {
          break;
        }
        total += read;
      }
      if (total > MAX_ENVELOPE_BYTES) {
        return null;
      }
      return Arrays.copyOf(buffer, total);
    }
  }

  private static boolean matchesIfNoneMatch(String header, String etag) {
    if (header == null || header.isBlank()) {
      return false;
    }
    for (String candidate : header.split(",")) {
      String trimmed = candidate.trim();
      if (trimmed.equals("*")) {
        return true;
      }
      if (trimmed.startsWith("W/")) {
        trimmed = trimmed.substring(2).trim();
      }
      if (trimmed.equals(etag)) {
        return true;
      }
    }
    return false;
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      StringBuilder hex = new StringBuilder();
      for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
        hex.append(String.format("%02x", value));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException("SHA-256 is not available", error);
    }
  }
}
