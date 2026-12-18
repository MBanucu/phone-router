package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Reads local Tailscale addresses with `tailscale ip -4`; absence yields no overlay candidates. */
public final class TailscaleCliAddresses implements TailscaleAddresses {
  private final List<String> command;
  private final Duration timeout;

  public TailscaleCliAddresses() {
    this(List.of("tailscale", "ip", "-4"), Duration.ofSeconds(2));
  }

  public TailscaleCliAddresses(List<String> command, Duration timeout) {
    if (command == null || command.isEmpty()) {
      throw new IllegalArgumentException("command must not be empty");
    }
    for (String part : command) {
      if (part == null || part.isBlank()) {
        throw new IllegalArgumentException("command parts must not be blank");
      }
    }
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("timeout must be positive");
    }
    this.command = List.copyOf(command);
    this.timeout = timeout;
  }

  @Override
  public List<String> current() {
    Process process = null;
    try {
      process = new ProcessBuilder(command).redirectErrorStream(true).start();
      process.getOutputStream().close();
      boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
      if (!finished) {
        process.destroyForcibly();
        return List.of();
      }
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (process.exitValue() != 0) {
        return List.of();
      }
      List<String> addresses = new ArrayList<>();
      for (String line : output.split("\\R")) {
        String trimmed = line.strip();
        if (!trimmed.isEmpty()) {
          addresses.add(trimmed);
        }
      }
      return List.copyOf(addresses);
    } catch (IOException error) {
      return List.of();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      return List.of();
    } finally {
      if (process != null && process.isAlive()) {
        process.destroyForcibly();
      }
    }
  }
}
