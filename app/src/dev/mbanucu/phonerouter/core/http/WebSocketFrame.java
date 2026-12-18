package dev.mbanucu.phonerouter.core.http;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** One RFC 6455 WebSocket frame. */
public record WebSocketFrame(Opcode opcode, boolean fin, byte[] payload) {
  public enum Opcode {
    CONTINUATION(0x0),
    TEXT(0x1),
    BINARY(0x2),
    CLOSE(0x8),
    PING(0x9),
    PONG(0xA);

    private final int code;

    Opcode(int code) {
      this.code = code;
    }

    public int code() {
      return code;
    }

    public boolean isControl() {
      return code >= 0x8;
    }

    public static Optional<Opcode> fromCode(int code) {
      for (Opcode opcode : values()) {
        if (opcode.code == code) {
          return Optional.of(opcode);
        }
      }
      return Optional.empty();
    }
  }

  public WebSocketFrame {
    if (opcode == null) {
      throw new IllegalArgumentException("opcode must not be null");
    }
    if (payload == null) {
      throw new IllegalArgumentException("payload must not be null");
    }
    payload = payload.clone();
    if (opcode.isControl() && (!fin || payload.length > 125)) {
      throw new IllegalArgumentException("control frames must be final and at most 125 bytes");
    }
  }

  @Override
  public byte[] payload() {
    return payload.clone();
  }

  public static WebSocketFrame pong(byte[] payload) {
    return new WebSocketFrame(Opcode.PONG, true, payload);
  }

  public static WebSocketFrame close(int statusCode, String reason) {
    if (statusCode < 1000 || statusCode > 4999) {
      throw new IllegalArgumentException("invalid close status code: " + statusCode);
    }
    byte[] reasonBytes = reason.getBytes(StandardCharsets.UTF_8);
    byte[] payload = new byte[2 + reasonBytes.length];
    payload[0] = (byte) (statusCode >>> 8);
    payload[1] = (byte) statusCode;
    System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.length);
    return new WebSocketFrame(Opcode.CLOSE, true, payload);
  }
}
