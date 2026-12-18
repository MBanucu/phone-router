package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** JVM tests for HTTP request parser hardening: transfer encoding, duplicates, header names. */
public final class HttpParserHardeningTest {
  public static void main(String[] args) throws Exception {
    rejectsChunkedTransferEncoding();
    rejectsDuplicateContentLengthWithMixedCase();
    rejectsDuplicateContentLengthEvenWhenEqual();
    rejectsMalformedHeaderName();
    normalizesHeaderNamesToLowerCase();
    System.out.println("PASS HttpParserHardeningTest");
  }

  private static void rejectsChunkedTransferEncoding() throws Exception {
    assertProtocolError(
        501,
        "POST /upload HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n"
            + "5\r\nhello\r\n0\r\n\r\n");
  }

  private static void rejectsDuplicateContentLengthWithMixedCase() throws Exception {
    assertProtocolError(
        400,
        "POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n"
            + "content-length: 5\r\n\r\nhello");
  }

  private static void rejectsDuplicateContentLengthEvenWhenEqual() throws Exception {
    assertProtocolError(
        400,
        "POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n"
            + "Content-Length: 5\r\n\r\nhello");
  }

  private static void rejectsMalformedHeaderName() throws Exception {
    assertProtocolError(400, "GET / HTTP/1.1\r\nHost: localhost\r\nBad Name: value\r\n\r\n");
  }

  private static void normalizesHeaderNamesToLowerCase() throws Exception {
    Request request = parse("GET / HTTP/1.1\r\nHost: localhost\r\nX-Request: abc\r\n\r\n");

    boolean hasLowercase =
        request.headers().keySet().stream().anyMatch(name -> name.equals("x-request"));
    boolean hasUppercase =
        request.headers().keySet().stream().anyMatch(name -> name.equals("X-Request"));
    assertTrue(hasLowercase, "header names must be lowercase: " + request.headers().keySet());
    assertTrue(!hasUppercase, "header names must be normalized: " + request.headers().keySet());
    assertEquals("abc", request.header("X-REQUEST"));
  }

  private static void assertProtocolError(int status, String raw) throws Exception {
    try {
      parse(raw);
      throw new AssertionError("expected HTTP parser rejection with status " + status);
    } catch (HttpProtocolException expected) {
      assertEquals(status, expected.status());
    }
  }

  private static Request parse(String raw) throws Exception {
    return HttpParser.parse(
        new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)),
        HttpServer.MAX_HEADER_BYTES,
        HttpServer.MAX_BODY_BYTES);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
