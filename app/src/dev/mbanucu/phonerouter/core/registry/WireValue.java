package dev.mbanucu.phonerouter.core.registry;

/** Registry enum that maps to a stable JSON wire value. */
interface WireValue {
  String wireValue();

  static <E extends Enum<E> & WireValue> E fromWire(Class<E> type, String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException(type.getSimpleName() + " must not be null");
    }
    for (E constant : type.getEnumConstants()) {
      if (constant.wireValue().equals(wireValue)) {
        return constant;
      }
    }
    throw new IllegalArgumentException(
        "unknown " + type.getSimpleName() + " wire value: " + wireValue);
  }
}
