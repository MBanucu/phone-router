package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.PublishedName;

/**
 * Public directory metadata for the existing phone sshd exposed as the ssh.<D> service. The host
 * key fingerprint is the pinned public identity from decision 0177; no token or private key is
 * included.
 */
public final class PhoneSshService {
  public static final String SERVICE_LABEL = "ssh";
  public static final String ORIGIN = "127.0.0.1:8022";
  public static final String PROCESS_LABEL = "sshd";
  public static final String HOST_KEY_FINGERPRINT =
      "SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso";

  private PhoneSshService() {}

  /** True for ssh.dir in development and ssh.<D> in production, and false for ssh-termux. */
  public static boolean isDirectoryName(String name) {
    if (name == null) {
      return false;
    }
    int dot = name.indexOf('.');
    return dot > 0 && name.substring(0, dot).equals(SERVICE_LABEL);
  }

  /** True when a published declaration maps the directory name to the phone sshd origin. */
  public static boolean isPublished(PublishedName published) {
    return published != null
        && isDirectoryName(published.name())
        && ORIGIN.equals(published.origin());
  }
}
