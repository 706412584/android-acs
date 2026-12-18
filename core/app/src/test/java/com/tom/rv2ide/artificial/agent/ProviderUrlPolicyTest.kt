/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.artificial.agent

import com.tom.rv2ide.ai.protocol.ModelProtocolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderUrlPolicyTest {

  private fun provider(id: String, baseUrl: String) =
      ProviderConfig(
          id,
          id,
          ModelProtocolType.OPENAI_COMPATIBLE,
          baseUrl,
          "key",
          arrayOf("model"),
      )

  @Test
  fun providerBaseUrlUsesServerUrlPolicy() {
    assertTrue(ProviderUrlPolicy.validateProvider(provider("p", "https://api.example.com/v1")).ok)
    assertTrue(ProviderUrlPolicy.validateProvider(provider("p", "http://127.0.0.1:11434/v1")).ok)
    assertEquals(
        ProviderUrlValidator.Outcome.CLEARTEXT_PUBLIC,
        ProviderUrlPolicy.validateProvider(provider("p", "http://api.example.com/v1")).outcome,
    )
    assertEquals(
        ProviderUrlValidator.Outcome.INVALID,
        ProviderUrlPolicy.validateProvider(provider("p", "ftp://example.com")).outcome,
    )
  }

  @Test
  fun stdioMcpServerSkipsUrlValidationWhileHttpDoesNot() {
    val stdio = McpServers.Server("npx", "local mcp", true, McpServers.TYPE_STDIO)
    assertTrue(ProviderUrlPolicy.validateMcpServer(stdio).ok)

    val httpLocal = McpServers.Server("http://localhost:3000/sse", "local", true, McpServers.TYPE_SSE)
    assertTrue(ProviderUrlPolicy.validateMcpServer(httpLocal).ok)

    val httpPublic = McpServers.Server("http://mcp.example.com/sse", "public", true, McpServers.TYPE_HTTP)
    assertFalse(ProviderUrlPolicy.validateMcpServer(httpPublic).ok)
    assertTrue(ProviderUrlPolicy.validateMcpServer(httpPublic, allowCleartextPublic = true).ok)
  }

  @Test
  fun problemsListsProvidersAndMcpServersButSkipsBlankProviderUrls() {
    val providers =
        listOf(
            provider("ok", "https://api.example.com"),
            provider("blank", ""),
            provider("bad", "http://api.example.com"),
        )
    val servers =
        listOf(
            McpServers.Server("https://mcp.example.com", "good", true, McpServers.TYPE_HTTP),
            McpServers.Server("http://mcp.example.com", "bad-mcp", true, McpServers.TYPE_HTTP),
        )

    val problems = ProviderUrlPolicy.problems(providers, servers)

    assertEquals(listOf("provider:bad", "mcp:bad-mcp"), problems.map { it.source })
    assertTrue(problems.all { it.outcome == ProviderUrlValidator.Outcome.CLEARTEXT_PUBLIC })
    assertTrue(ProviderUrlPolicy.problems(providers, servers, allowCleartextPublic = true).isEmpty())
  }
}
