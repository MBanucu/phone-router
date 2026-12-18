package dev.mbanucu.phonerouter.core;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;

/** JVM test for the directory request handler. */
public final class RouterHandlerTest {
    public static void main(String[] args) throws Exception {
        unknownPathReturnsNotFound();
        System.out.println("PASS RouterHandlerTest");
    }

    private static void unknownPathReturnsNotFound() throws Exception {
        RouterHandler handler = new RouterHandler();
        Request request = new Request("GET", "/missing", Collections.emptyMap(), new byte[0]);

        Response response = handler.handle(request);

        assertEquals(404, response.status());
        assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
        assertEquals("Not Found", new String(response.body(), StandardCharsets.UTF_8));
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
