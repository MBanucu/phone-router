package dev.mbanucu.phonerouter.core.graph;

import java.util.OptionalLong;

/** Live agent connection state and last activity reported for a gadget. */
public interface AgentPresence {
  AgentPresence NONE =
      new AgentPresence() {
        @Override
        public boolean connected(String gadget) {
          return false;
        }

        @Override
        public OptionalLong lastSeen(String gadget) {
          return OptionalLong.empty();
        }
      };

  boolean connected(String gadget);

  OptionalLong lastSeen(String gadget);
}
