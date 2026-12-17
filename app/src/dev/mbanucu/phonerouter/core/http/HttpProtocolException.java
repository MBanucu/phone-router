package dev.mbanucu.phonerouter.core.http;

/** A request that violates HTTP syntax or the server's limits. */
final class HttpProtocolException extends Exception {
    private final int status;

    HttpProtocolException(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }
}
