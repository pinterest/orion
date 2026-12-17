/*******************************************************************************
 * Copyright 2026 Pinterest, Inc.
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.pinterest.orion.core.actions.Action;
import com.pinterest.orion.core.actions.generic.NodeAction;
import com.pinterest.orion.core.actions.kafka.KafkaBrokerActions.KafkaBrokerRestartAction;
import com.pinterest.orion.core.kafka.KafkaCluster;
import com.pinterest.orion.core.kafka.KafkaTopicDescription;
import com.pinterest.orion.core.kafka.KafkaTopicPartitionInfo;

import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartitionInfo;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class TestKafkaBrokerRestartAction {

  private static final String BROKER = "5139";

  private KafkaCluster cluster;
  private KafkaBrokerRestartAction action;

  @Before
  public void init() {
    cluster = Mockito.mock(KafkaCluster.class);
    action = new KafkaBrokerRestartAction();
    action.setAttribute(KafkaBrokerRestartAction.ATTR_WAIT_FOR_CATCH_UP_KEY, true);
    action.setAttribute(NodeAction.POSTHEALTHCHECK_INTERVAL, 10);
    action.setAttribute(KafkaBrokerRestartAction.ATTR_CATCH_UP_STALL_TIMEOUT_MS_KEY, 200);
    action.setAttribute(NodeAction.RECOVERY_TIMEOUT, 10_000);
  }

  @Test
  public void testSucceedsWhileBrokerKeepsCatchingUp() throws Exception {
    // Out-of-sync counts seen after the 19:57 restart of broker 5139, with repeated samples
    // standing in for the time between ISR changes.
    Mockito.when(cluster.brokerOutOfSyncPartitionCount(BROKER))
        .thenReturn(201, 201, 134, 133, 133, 107, 84, 67, 67, 40, 0);

    action.waitForBrokerToCatchUp(cluster, BROKER);

    assertEquals(Action.Status.SUCCEEDED, action.getStatus());
  }

  @Test
  public void testFailsWhenCatchUpStalls() throws Exception {
    Mockito.when(cluster.brokerOutOfSyncPartitionCount(BROKER)).thenReturn(201, 134, 67);

    action.waitForBrokerToCatchUp(cluster, BROKER);

    assertEquals(Action.Status.FAILED, action.getStatus());
    assertTrue(action.getResult().getErr().contains("made no catch-up progress"));
    assertTrue(action.getResult().getErr().contains("67 partitions"));
  }

  @Test
  public void testFailsAtRecoveryTimeoutEvenWhileProgressing() throws Exception {
    action.setAttribute(NodeAction.RECOVERY_TIMEOUT, 300);
    AtomicInteger outOfSync = new AtomicInteger(1_000_000);
    Mockito.when(cluster.brokerOutOfSyncPartitionCount(BROKER))
        .thenAnswer(invocation -> outOfSync.decrementAndGet());

    action.waitForBrokerToCatchUp(cluster, BROKER);

    assertEquals(Action.Status.FAILED, action.getStatus());
    assertTrue(action.getResult().getErr().contains("did not catch up within 300 ms"));
  }

  @Test
  public void testUrpFetchErrorsDoNotCountAsProgress() throws Exception {
    Mockito.when(cluster.brokerOutOfSyncPartitionCount(BROKER))
        .thenThrow(new TimeoutException("admin client timed out"));

    action.waitForBrokerToCatchUp(cluster, BROKER);

    assertEquals(Action.Status.FAILED, action.getStatus());
    assertTrue(action.getResult().getErr().contains("made no catch-up progress"));
  }

  @Test
  public void testBrokerOutOfSyncPartitionCount() throws Exception {
    Node b1 = new Node(5138, "b1", 9092);
    Node b2 = new Node(5139, "b2", 9092);
    Node b3 = new Node(5140, "b3", 9092);
    Map<Integer, KafkaTopicPartitionInfo> partitions = new HashMap<>();
    // 5139 is a replica but not in the ISR
    partitions.put(0, partition(0, b3, Arrays.asList(b2, b3, b1), Arrays.asList(b3, b1)));
    partitions.put(1, partition(1, b1, Arrays.asList(b1, b2, b3), Arrays.asList(b1, b3)));
    // under-replicated, but 5139 is in the ISR
    partitions.put(2, partition(2, b3, Arrays.asList(b3, b1, b2), Arrays.asList(b3, b2)));
    Map<String, KafkaTopicDescription> urps =
        Collections.singletonMap("mp_raw", new KafkaTopicDescription("mp_raw", false, partitions));

    KafkaCluster realCluster = Mockito.mock(KafkaCluster.class);
    Mockito.when(realCluster.getURPFromClusters()).thenReturn(urps);
    Mockito.when(realCluster.brokerOutOfSyncPartitionCount(Mockito.anyString())).thenCallRealMethod();
    Mockito.when(realCluster.brokerHealthy(Mockito.anyString())).thenCallRealMethod();

    assertEquals(2, realCluster.brokerOutOfSyncPartitionCount("5139"));
    assertEquals(1, realCluster.brokerOutOfSyncPartitionCount("5138"));
    assertEquals(0, realCluster.brokerOutOfSyncPartitionCount("5140"));
    assertFalse(realCluster.brokerHealthy("5139"));
    assertTrue(realCluster.brokerHealthy("5140"));
  }

  private static KafkaTopicPartitionInfo partition(int id, Node leader, List<Node> replicas, List<Node> isr) {
    return new KafkaTopicPartitionInfo(new TopicPartitionInfo(id, leader, replicas, isr));
  }
}
