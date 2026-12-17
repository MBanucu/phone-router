package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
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
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty()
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
        String line;
        while ((line = lines.readLine()) != null) {
            if (line.isEmpty()) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new HttpProtocolException(400, "Malformed header line");
            }
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (name.isEmpty()) {
                throw new HttpProtocolException(400, "Malformed header name");
            }
            if ("Content-Length".equalsIgnoreCase(name)) {
                long length;
                try {
                    length = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    throw new HttpProtocolException(400, "Invalid Content-Length");
                }
                if (length < 0) {
                    throw new HttpProtocolException(400, "Invalid Content-Length");
                }
                if (length > maxBodyBytes) {
                    throw new HttpProtocolException(413, "Payload too large");
                }
                String previous = headers.get(name);
                if (previous != null && !previous.equals(value)) {
                    throw new HttpProtocolException(400, "Conflicting Content-Length");
                }
                contentLength = length;
            }
            String previous = headers.get(name);
            if (previous != null && !"Content-Length".equalsIgnoreCase(name)) {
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
