package dev.mbanucu.phonerouter.core.ui;

/** When and by which actor a gadget token was last created. */
public record GadgetTokenOrigin(long createdAt, String actor) {
  public GadgetTokenOrigin {
    if (createdAt < 0) {
      throw new IllegalArgumentException("createdAt must not be negative: " + createdAt);
    }
    if (actor == null || actor.isBlank()) {
      throw new IllegalArgumentException("actor must not be blank");
    }
    actor = actor.strip();
  }
}
