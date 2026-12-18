package dev.mbanucu.phonerouter.core.json;

/** Raised when JSON text does not match the expected syntax. */
public final class JsonException extends IllegalArgumentException {
  public JsonException(String message) {
    super(message);
  }
}
