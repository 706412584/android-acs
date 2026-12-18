/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 服务商管理投影的多 key 三向转换（of / draft / toConfig）不能丢字段。 */
class ProviderManageModelsTest {

  @Test
  fun roundTripPreservesMultiKeyState() {
    val item =
        ManageProviderItem.draft(
            id = "p",
            label = "P",
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-a",
            slots = listOf("m", "", "", ""),
            keys =
                listOf(
                    ManageProviderKey("k1", "sk-a", "工作号", true),
                    ManageProviderKey("k2", "sk-b", "备用", true)),
            activeKeyId = "k2",
            keyRotationEnabled = true,
            rotationStatusCodes = listOf(401, 418),
        )

    val config = item.toConfig()
    assertEquals(2, config.apiKeys.size)
    assertEquals("k2", config.activeKeyId)
    assertEquals("sk-b", config.apiKey)
    assertTrue(config.isKeyRotationEnabled)
    assertEquals(listOf(401, 418), config.rotationStatusCodes)

    val back = ManageProviderItem.of(config)
    assertEquals(item.keys, back.keys)
    assertEquals("k2", back.activeKeyId)
    assertTrue(back.keyRotationEnabled)
    assertEquals(listOf(401, 418), back.rotationStatusCodes)
  }

  @Test
  fun singleKeyDraftStillProducesLegacyKey() {
    val item =
        ManageProviderItem.draft(
            id = "p",
            label = "P",
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-only",
            slots = listOf("m"),
        )
    val config = item.toConfig()
    assertEquals("sk-only", config.apiKey)
    assertEquals(1, config.apiKeys.size)
  }
}
