package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Parses one HTTP/1.x request from a stream. */
final class HttpParser {
  private HttpParser() {}

  static Request parse(InputStream in, int maxHeaderBytes, int maxBodyBytes)
      throws IOException, HttpProtocolException {
    LineReader lines = new LineReader(in, maxHeaderBytes);

    String requestLine = lines.readLine();
    if (requestLine == null || requestLine.isEmpty()) {
      throw new HttpProtocolException(400, "Empty request");
    }
    String[] parts = requestLine.split(" ", 3);
    if (parts.length != 3
        || parts[0].isEmpty()
        || parts[1].isEmpty()
        || !parts[2].startsWith("HTTP/")) {
      throw new HttpProtocolException(400, "Malformed request line");
    }
    String method = parts[0];
    String target = parts[1];
    String version = parts[2];
    if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
      throw new HttpProtocolException(400, "Unsupported HTTP version");
    }

    Map<String, String> headers = new LinkedHashMap<>();
    long contentLength = 0;
    boolean contentLengthSeen = false;
    String line;
    while ((line = lines.readLine()) != null) {
      if (line.isEmpty()) {
        break;
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new HttpProtocolException(400, "Malformed header line");
      }
      String rawName = line.substring(0, colon);
      validateHeaderName(rawName);
      String name = rawName.toLowerCase(Locale.ROOT);
      String value = line.substring(colon + 1).trim();
      validateHeaderValue(value);
      if ("transfer-encoding".equals(name)) {
        throw new HttpProtocolException(501, "Transfer-Encoding not supported");
      }
      if ("content-length".equals(name)) {
        if (contentLengthSeen) {
          throw new HttpProtocolException(400, "Duplicate Content-Length");
        }
        contentLengthSeen = true;
        long length = parseContentLength(value);
        if (length > maxBodyBytes) {
          throw new HttpProtocolException(413, "Payload too large");
        }
        contentLength = length;
      }
      String previous = headers.get(name);
      if ("content-length".equals(name)) {
        headers.put(name, value);
      } else if (previous != null) {
        headers.put(name, previous + ", " + value);
      } else {
        headers.put(name, value);
      }
    }

    byte[] body = new byte[(int) contentLength];
    int read = 0;
    while (read < body.length) {
      int n = in.read(body, read, body.length - read);
      if (n == -1) {
        throw new HttpProtocolException(400, "Unexpected end of body");
      }
      read += n;
    }
    return new Request(method, target, headers, body);
  }

  private static long parseContentLength(String value) throws HttpProtocolException {
    if (value.isEmpty()) {
      throw new HttpProtocolException(400, "Invalid Content-Length");
    }
    for (int index = 0; index < value.length(); index++) {
      char c = value.charAt(index);
      if (c < '0' || c > '9') {
        throw new HttpProtocolException(400, "Invalid Content-Length");
      }
    }
    try {
      long length = Long.parseLong(value);
      if (length < 0) {
        throw new HttpProtocolException(400, "Invalid Content-Length");
      }
      return length;
    } catch (NumberFormatException e) {
      throw new HttpProtocolException(400, "Invalid Content-Length");
    }
  }

  private static void validateHeaderName(String name) throws HttpProtocolException {
    if (name.isEmpty()) {
      throw new HttpProtocolException(400, "Malformed header name");
    }
    for (int index = 0; index < name.length(); index++) {
      if (!isTokenCharacter(name.charAt(index))) {
        throw new HttpProtocolException(400, "Malformed header name");
      }
    }
  }

  private static void validateHeaderValue(String value) throws HttpProtocolException {
    for (int index = 0; index < value.length(); index++) {
      char c = value.charAt(index);
      if ((c < 0x20 && c != '\t') || c == 0x7f) {
        throw new HttpProtocolException(400, "Malformed header value");
      }
    }
  }

  private static boolean isTokenCharacter(char c) {
    if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9') {
      return true;
    }
    return "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
  }

  private static final class LineReader {
    private final InputStream in;
    private final int maxBytes;
    private int used;

    LineReader(InputStream in, int maxBytes) {
      this.in = in;
      this.maxBytes = maxBytes;
    }

    String readLine() throws IOException, HttpProtocolException {
      ByteArrayOutputStream line = new ByteArrayOutputStream();
      while (true) {
        int b = in.read();
        if (b == -1) {
          if (used == 0 && line.size() == 0) {
            return null;
          }
          if (line.size() == 0) {
            return null;
          }
          throw new HttpProtocolException(400, "Unexpected end of request");
        }
        used++;
        if (used > maxBytes) {
          throw new HttpProtocolException(431, "Request headers too large");
        }
        if (b == '\n') {
          break;
        }
        line.write(b);
      }
      byte[] bytes = line.toByteArray();
      int length = bytes.length;
      if (length > 0 && bytes[length - 1] == '\r') {
        length--;
      }
      return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
    }
  }
}
