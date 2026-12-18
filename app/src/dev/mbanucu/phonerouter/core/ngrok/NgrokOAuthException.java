package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Objects;
import java.util.regex.Pattern;

/** OAuth token endpoint error carrying a bounded, token-free OAuth error code. */
public final class NgrokOAuthException extends IOException {
  private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
  private final String errorCode;

  public NgrokOAuthException(String errorCode, String message) {
    super(Objects.requireNonNull(message, "message"));
    this.errorCode =
        errorCode != null && SAFE_CODE.matcher(errorCode).matches() ? errorCode : "oauth_error";
  }

  public String errorCode() {
    return errorCode;
  }
}
