/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.agent;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** KEY_SWITCHED 事件的结构化字段（UI 靠它们显示从哪条 key 切到哪条）。 */
final class AgentEventKeySwitchTest {

  @Test
  void keySwitchedCarriesLabelsAndCounters() {
    AgentEvent event = AgentEvent.keySwitched(1, 2, "工作号", "备用");
    assertEquals(AgentEvent.Type.KEY_SWITCHED, event.getType());
    assertEquals(1, event.getRetryAttempt());
    assertEquals(2, event.getRetryMaxAttempts());
    assertEquals("工作号", event.getKeySwitchFromLabel());
    assertEquals("备用", event.getKeySwitchToLabel());
    assertTrue(event.getMessage().contains("工作号"));
    assertTrue(event.getMessage().contains("备用"));
  }

  @Test
  void nullLabelsBecomeEmptyStrings() {
    AgentEvent event = AgentEvent.keySwitched(1, 1, null, null);
    assertEquals("", event.getKeySwitchFromLabel());
    assertEquals("", event.getKeySwitchToLabel());
  }
}
