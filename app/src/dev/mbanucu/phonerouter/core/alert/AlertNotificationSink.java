package dev.mbanucu.phonerouter.core.alert;

/** Thin port over Android notifications; the Android adapter posts the given title and text. */
@FunctionalInterface
public interface AlertNotificationSink {
  void post(String title, String text);
}
