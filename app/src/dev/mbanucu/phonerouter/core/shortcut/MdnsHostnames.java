package dev.mbanucu.phonerouter.core.shortcut;

import java.util.List;

/** Supplies phone hostnames advertised over mDNS; replaced by a fake in JVM tests. */
@FunctionalInterface
public interface MdnsHostnames {
  List<String> current();
}
