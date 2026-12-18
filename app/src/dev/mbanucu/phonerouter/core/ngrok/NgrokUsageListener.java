package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Objects;

/**
 * Connects HttpServer raw traffic accounting to the ngrok quota tracker for classified requests.
 */
public final class NgrokUsageListener implements HttpServer.TrafficListener {
  private final NgrokQuotaTracker tracker;
  private final NgrokTrafficClassifier classifier;

  public NgrokUsageListener(NgrokQuotaTracker tracker, NgrokTrafficClassifier classifier) {
    this.tracker = Objects.requireNonNull(tracker, "tracker");
    this.classifier = Objects.requireNonNull(classifier, "classifier");
  }

  @Override
  public Observer onRequest(Request request) {
    if (!classifier.isNgrokControlPlane(request)) {
      return null;
    }
    tracker.recordRequest();
    return new Observer() {
      @Override
      public void bytesRead(long count) {
        tracker.recordBytes(count);
      }

      @Override
      public void bytesWritten(long count) {
        tracker.recordBytes(count);
      }
    };
  }
}
