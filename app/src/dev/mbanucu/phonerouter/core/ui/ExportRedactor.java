package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AddressPrivacy;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Removes secrets and local/private addresses from text leaving the admin view. */
final class ExportRedactor {
  static final String SECRET = "[redacted-secret]";
  static final String PRIVATE_ADDRESS = "[redacted-private-address]";
  private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
  private static final Pattern SECRET_ASSIGNMENT =
      Pattern.compile("(?i)\\b(token|secret|password|authorization)\\s*[=:]\\s*[^\\s,;]+");
  private static final Pattern LONG_TOKEN = Pattern.compile("\\b[A-Za-z0-9_-]{32,}\\b");
  private static final Pattern NGROK_TOKEN = Pattern.compile("\\bngrok_[A-Za-z0-9_]{8,}\\b");
  private static final Pattern URL = Pattern.compile("\\b(?:https?|tcp)://[^\\s,;\"']+");
  private static final Pattern HOST_PORT =
      Pattern.compile("\\b(?:localhost|[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+):\\d{1,5}\\b");
  private static final Pattern IPV6 =
      Pattern.compile(
          "(?i)(\\[[0-9a-f:]*:[0-9a-f:]*\\]"
              + "|(?<![0-9a-f:])[0-9a-f:]*::[0-9a-f:]*"
              + "|(?<![0-9a-f:])(?:[0-9a-f]{1,4}:){3,}[0-9a-f]{0,4})(?![0-9a-f:])");
  private static final Pattern IPV4 = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b");
  private static final Pattern LOCAL_HOST =
      Pattern.compile(
          "(?i)\\b(?:localhost|[a-z0-9-]+(?:\\.(?:local|lan|internal|home\\.arpa)))\\.?\\b");

  private ExportRedactor() {}

  static String redact(String value) {
    String redacted = replaceAll(value, BEARER, ignored -> SECRET);
    redacted = replaceAll(redacted, SECRET_ASSIGNMENT, ignored -> SECRET);
    redacted = replaceAll(redacted, LONG_TOKEN, ignored -> SECRET);
    redacted = replaceAll(redacted, NGROK_TOKEN, ignored -> SECRET);
    redacted = replaceAll(redacted, URL, ExportRedactor::redactIfLocal);
    redacted = replaceAll(redacted, HOST_PORT, ExportRedactor::redactIfLocal);
    redacted = replaceAll(redacted, IPV6, ExportRedactor::redactIfLocal);
    redacted = replaceAll(redacted, IPV4, ExportRedactor::redactIfLocal);
    return replaceAll(redacted, LOCAL_HOST, ExportRedactor::redactIfLocal);
  }

  private static String redactIfLocal(String candidate) {
    return AddressPrivacy.isLocalAddress(candidate) ? PRIVATE_ADDRESS : candidate;
  }

  private static String replaceAll(
      String value, Pattern pattern, UnaryOperator<String> replacement) {
    Matcher matcher = pattern.matcher(value);
    StringBuilder output = new StringBuilder();
    while (matcher.find()) {
      matcher.appendReplacement(
          output, Matcher.quoteReplacement(replacement.apply(matcher.group())));
    }
    matcher.appendTail(output);
    return output.toString();
  }
}
