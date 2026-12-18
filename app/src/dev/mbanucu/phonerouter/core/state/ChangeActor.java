package dev.mbanucu.phonerouter.core.state;

/** Origin of a shared app state change: in-app UI, shell/adb or background system work. */
public enum ChangeActor {
  UI("ui"),
  ADB("adb"),
  SYSTEM("system");

  private final String wireValue;

  ChangeActor(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }
}
