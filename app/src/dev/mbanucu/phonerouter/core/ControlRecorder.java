package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.audit.AuditAction;

/** Records audited control actions and raises operational alerts through production sinks. */
public interface ControlRecorder {
  ControlRecorder NONE =
      new ControlRecorder() {
        @Override
        public void recordAudit(long now, AuditAction action, String service, String reason) {}

        @Override
        public void fireAlert(AlertEvent event) {}
      };

  void recordAudit(long now, AuditAction action, String service, String reason);

  void fireAlert(AlertEvent event);
}
