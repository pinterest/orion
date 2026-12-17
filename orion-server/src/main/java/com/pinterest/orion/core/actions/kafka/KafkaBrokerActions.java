/*******************************************************************************
 * Copyright 2020 Pinterest, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *******************************************************************************/
package com.pinterest.orion.core.actions.kafka;

import com.pinterest.orion.common.NodeCmd;
import com.pinterest.orion.core.actions.generic.GenericActions;
import com.pinterest.orion.core.kafka.KafkaCluster;

public class KafkaBrokerActions {

  public static class KafkaBrokerRestartAction extends GenericActions.ServiceRestartAction {
    public static final String ATTR_ONLY_CHECK_BROKER_URPS_KEY = "only_check_node_urps";
    // When set, validation waits for this broker to rejoin the ISR of all its partitions and only
    // fails if catch-up stalls or exceeds recoveryTimeout, instead of requiring a fully healthy
    // cluster within actionTimeout. Meant for restarting a failed broker, not for rolling restarts.
    public static final String ATTR_WAIT_FOR_CATCH_UP_KEY = "wait_for_catch_up";
    public static final String ATTR_CATCH_UP_STALL_TIMEOUT_MS_KEY = "catch_up_stall_timeout_ms";
    private static final int DEFAULT_CATCH_UP_STALL_TIMEOUT_MS = 300_000; // 5 minutes

    @Override
    public NodeCmd runNodeAction(int timeout) throws Exception {
      return super.runNodeAction(timeout);
    }

    @Override
    protected void postActionValidation() throws Exception {
      if (!containsAttribute(ATTR_WAIT_FOR_CATCH_UP_KEY)
          || !Boolean.TRUE.equals(getAttribute(ATTR_WAIT_FOR_CATCH_UP_KEY).getValue())) {
        super.postActionValidation();
        return;
      }
      waitForBrokerToCatchUp((KafkaCluster) node.getCluster(), nodeId);
    }

    void waitForBrokerToCatchUp(KafkaCluster cluster, String brokerId) throws InterruptedException {
      int recoveryTimeout = intAttribute(RECOVERY_TIMEOUT, DEFAULT_RECOVERY_TIMEOUT_MS);
      int interval = intAttribute(POSTHEALTHCHECK_INTERVAL, DEFAULT_HEALTHCHECK_INTERVAL_MS);
      int stallTimeout = intAttribute(ATTR_CATCH_UP_STALL_TIMEOUT_MS_KEY, DEFAULT_CATCH_UP_STALL_TIMEOUT_MS);
      long start = System.currentTimeMillis();
      long lastProgress = start;
      int fewestOutOfSync = Integer.MAX_VALUE;
      while (true) {
        try {
          int outOfSync = cluster.brokerOutOfSyncPartitionCount(brokerId);
          if (outOfSync == 0) {
            getResult().appendOut("Broker " + brokerId + " is back in the ISR of all its partitions");
            markSucceeded();
            return;
          }
          if (outOfSync < fewestOutOfSync) {
            fewestOutOfSync = outOfSync;
            lastProgress = System.currentTimeMillis();
            getResult().appendOut("Broker " + brokerId + " is still out of sync on " + outOfSync + " partitions");
          }
        } catch (Exception e) {
          getResult().appendErr("Failed to fetch URP status for broker " + brokerId + ": " + e);
        }
        long now = System.currentTimeMillis();
        if (now - lastProgress >= stallTimeout) {
          markFailed("Broker " + brokerId + " made no catch-up progress in " + stallTimeout
              + " ms, still out of sync on " + fewestOutOfSync + " partitions");
          return;
        }
        if (now - start >= recoveryTimeout) {
          markFailed("Broker " + brokerId + " did not catch up within " + recoveryTimeout
              + " ms, still out of sync on " + fewestOutOfSync + " partitions");
          return;
        }
        Thread.sleep(interval);
      }
    }

    private int intAttribute(String key, int defaultValue) {
      if (!containsAttribute(key)) {
        return defaultValue;
      }
      Number value = getAttribute(key).getValue();
      return value.intValue();
    }

    public boolean isServiceHealthy(long lastCheckTimestamp) {
      boolean checkAgent = false;
      boolean onlyCheckBrokerURPs = false;
      if (containsAttribute("checkAgent")) {
        checkAgent = getAttribute("checkAgent").getValue();
      }
      if (containsAttribute(ATTR_ONLY_CHECK_BROKER_URPS_KEY)) {
        onlyCheckBrokerURPs = true;
      }

      boolean ret = true;
      if (checkAgent) {
        ret = super.isServiceHealthy(lastCheckTimestamp);
      }

      if (onlyCheckBrokerURPs) {
        ret &= ((KafkaCluster) node.getCluster()).brokerHealthy(nodeId);
      } else {
        ret &= node.getCluster().clusterHealthy();
      }
      return ret;
    }

  }

}