package dev.mbanucu.phonerouter.core.shortcut;

/** One service lookup context handed to candidate sources. */
public record CandidateRequest(String service, int port) {

  public CandidateRequest {
    service = ShortcutValidation.requireService(service);
    port = ShortcutValidation.requirePort(port);
  }
}
