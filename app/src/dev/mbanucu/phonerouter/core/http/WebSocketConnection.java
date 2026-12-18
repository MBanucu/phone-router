package dev.mbanucu.phonerouter.core.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.Objects;

/** Framed RFC 6455 connection after the HTTP upgrade handshake. */
public final class WebSocketConnection {
  public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;

  private final InputStream in;
  private final OutputStream out;

  public WebSocketConnection(InputStream in, OutputStream out) {
    this.in = Objects.requireNonNull(in, "in");
    this.out = Objects.requireNonNull(out, "out");
  }

  public WebSocketFrame readFrame() throws IOException {
    int first = firstFrameByte();
    int second = nextByte();
    boolean fin = (first & 0x80) != 0;
    if ((first & 0x70) != 0) {
      throw new WebSocketProtocolException(1002, "reserved bits must be zero");
    }
    WebSocketFrame.Opcode opcode =
        WebSocketFrame.Opcode.fromCode(first & 0x0F)
            .orElseThrow(() -> new WebSocketProtocolException(1002, "unknown opcode"));
    if ((second & 0x80) == 0) {
      throw new WebSocketProtocolException(1002, "client frames must be masked");
    }
    long length = readLength(second & 0x7F);
    if (length > MAX_PAYLOAD_BYTES) {
      throw new WebSocketProtocolException(1009, "payload too large");
    }
    if (opcode.isControl() && (!fin || length > 125)) {
      throw new WebSocketProtocolException(1002, "invalid control frame");
    }
    byte[] mask = readFully(4);
    byte[] payload = readFully((int) length);
    for (int i = 0; i < payload.length; i++) {
      payload[i] ^= mask[i % mask.length];
    }
    return new WebSocketFrame(opcode, fin, payload);
  }

  public void send(WebSocketFrame frame) throws IOException {
    Objects.requireNonNull(frame, "frame");
    byte[] payload = frame.payload();
    synchronized (out) {
      out.write((frame.fin() ? 0x80 : 0) | frame.opcode().code());
      writeLength(payload.length);
      out.write(payload);
      out.flush();
    }
  }

  public void sendClose(int statusCode, String reason) throws IOException {
    send(WebSocketFrame.close(statusCode, reason));
  }

  /** Closes the underlying streams/socket so revoked or failed live sockets terminate. */
  public void close() {
    try {
      in.close();
    } catch (IOException ignored) {
      // Best-effort close of an already broken connection.
    }
    try {
      out.close();
    } catch (IOException ignored) {
      // Best-effort close of an already broken connection.
    }
  }

  private long readLength(int marker) throws IOException {
    if (marker <= 125) {
      return marker;
    }
    if (marker == 126) {
      return ((long) nextByte() << 8) | nextByte();
    }
    long length = 0;
    for (int i = 0; i < 8; i++) {
      length = (length << 8) | nextByte();
    }
    if (length < 0) {
      throw new WebSocketProtocolException(1002, "invalid payload length");
    }
    return length;
  }

  private void writeLength(int length) throws IOException {
    if (length <= 125) {
      out.write(length);
    } else if (length <= 0xFFFF) {
      out.write(126);
      out.write((length >>> 8) & 0xFF);
      out.write(length & 0xFF);
    } else {
      out.write(127);
      for (int shift = 56; shift >= 0; shift -= 8) {
        out.write((int) ((long) length >>> shift) & 0xFF);
      }
    }
  }

  private int firstFrameByte() throws IOException {
    try {
      return nextByte();
    } catch (SocketTimeoutException idle) {
      send(new WebSocketFrame(WebSocketFrame.Opcode.PING, true, new byte[0]));
      try {
        return nextByte();
      } catch (SocketTimeoutException pingTimeout) {
        throw new SocketTimeoutException("websocket ping timeout");
      }
    }
  }

  private int nextByte() throws IOException {
    int b = in.read();
    if (b < 0) {
      throw new IOException("unexpected end of WebSocket stream");
    }
    return b;
  }

  private byte[] readFully(int length) throws IOException {
    byte[] bytes = new byte[length];
    int read = 0;
    while (read < length) {
      int n = in.read(bytes, read, length - read);
      if (n < 0) {
        throw new IOException("unexpected end of WebSocket stream");
      }
      read += n;
    }
    return bytes;
  }
}
