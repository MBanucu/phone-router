package dev.mbanucu.phonerouter.core.json;

import java.util.List;

/** JVM tests for strict JsonObject boundary accessors. */
public final class JsonObjectTest {
  public static void main(String[] args) {
    exposesBoundedFieldNames();
    parsesOptionalObjectListsStrictly();
    System.out.println("PASS JsonObjectTest");
  }

  private static void exposesBoundedFieldNames() {
    JsonObject object = JsonObject.parse("{\"a\":1,\"b\":\"two\"}");
    assertEquals(java.util.Set.of("a", "b"), object.fieldNames());
  }

  private static void parsesOptionalObjectListsStrictly() {
    JsonObject object = JsonObject.parse("{\"items\":[{\"name\":\"one\"},{\"name\":\"two\"}]}");
    List<JsonObject> items = object.optionalObjectList("items");
    assertEquals(2, items.size());
    assertEquals("one", items.get(0).requireString("name"));
    assertEquals(List.of(), JsonObject.parse("{}").optionalObjectList("items"));
    assertThrows(
        IllegalArgumentException.class,
        () -> JsonObject.parse("{\"items\":[\"bad\"]}").optionalObjectList("items"));
    assertThrows(
        IllegalArgumentException.class,
        () -> JsonObject.parse("{\"items\":{}}").optionalObjectList("items"));
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
