package dev.mbanucu.phonerouter;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Runs {@code *Test} main classes in one JVM without re-launching or re-instrumenting it. */
public final class TestRunner {
  private TestRunner() {}

  public static void main(String[] args) {
    if (args.length == 0) {
      System.err.println("usage: TestRunner <fully-qualified-test-class>...");
      System.exit(2);
    }
    int passed = 0;
    for (String name : args) {
      System.out.println("== " + name);
      Throwable failure = run(name);
      if (failure != null) {
        System.out.println("FAIL " + name);
        failure.printStackTrace(System.out);
        System.out.flush();
        System.exit(1);
      }
      passed++;
    }
    System.out.println("Runner: " + passed + " test class(es) passed");
  }

  private static Throwable run(String className) {
    try {
      Class<?> testClass = Class.forName(className);
      Method main = testClass.getMethod("main", String[].class);
      if (!Modifier.isStatic(main.getModifiers())) {
        return new IllegalStateException(className + ".main(String[]) is not static");
      }
      main.invoke(null, (Object) new String[0]);
      return null;
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      return cause == null ? failure : cause;
    } catch (Throwable failure) {
      return failure;
    }
  }
}
