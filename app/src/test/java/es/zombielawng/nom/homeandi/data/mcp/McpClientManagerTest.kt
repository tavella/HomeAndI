package es.zombielawng.nom.homeandi.data.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/**
 * Phase 8.2: unit tests for [McpClientManager] helper functions.
 * Ports the pure-function tests from iOS `MCPClientManagerTests.swift`.
 */
class McpClientManagerTest {

    // MARK: - Tool Namespacing

    @Test
    fun exposedToolName_basicSanitization() {
        val serverID = "12345678-1234-1234-1234-123456789012"
        val result = McpClientManager.exposedToolName(serverID, "my_tool")
        assertEquals("mcp_12345678__my_tool", result)
    }

    @Test
    fun exposedToolName_specialCharsReplaced() {
        val serverID = "abcdef01-2345-6789-abcd-ef0123456789"
        val result = McpClientManager.exposedToolName(serverID, "tool@name#123!")
        assertEquals("mcp_abcdef01__tool_name_123_", result)
    }

    @Test
    fun exposedToolName_truncationAt64Chars() {
        val serverID = "12345678-1234-1234-1234-123456789012"
        val longName = "a".repeat(100)
        val result = McpClientManager.exposedToolName(serverID, longName)
        assertTrue(result.length <= 64)
        assertTrue(result.startsWith("mcp_12345678__"))
    }

    @Test
    fun exposedToolName_uppercaseHexLowercased() {
        val serverID = "ABCDEF01-2345-6789-ABCD-EF0123456789"
        val result = McpClientManager.exposedToolName(serverID, "test")
        assertEquals("mcp_abcdef01__test", result)
    }

    // MARK: - Argument Decoding

    @Test
    fun decodeArguments_emptyString_returnsNull() {
        val result = McpClientManager.decodeArguments("")
        assertNull(result)
    }

    @Test
    fun decodeArguments_emptyObject_returnsNull() {
        val result = McpClientManager.decodeArguments("{}")
        assertNull(result)
    }

    @Test
    fun decodeArguments_whitespaceOnly_returnsNull() {
        val result = McpClientManager.decodeArguments("   \n  ")
        assertNull(result)
    }

    @Test
    fun decodeArguments_validObject_returnsParsed() {
        val result = McpClientManager.decodeArguments("""{"key":"value"}""")
        assertNotNull(result)
        assertEquals("value", result?.get("key")?.asString)
    }

    @Test(expected = McpClientException::class)
    fun decodeArguments_nonObject_throws() {
        McpClientManager.decodeArguments("""["not","an","object"]""")
    }

    // MARK: - Token Fingerprint

    @Test
    fun tokenFingerprint_null_returnsEmpty() {
        val result = McpClientManager.tokenFingerprint(null)
        assertEquals("", result)
    }

    @Test
    fun tokenFingerprint_empty_returnsEmpty() {
        val result = McpClientManager.tokenFingerprint("")
        assertEquals("", result)
    }

    @Test
    fun tokenFingerprint_deterministic() {
        val token = "my-secret-token"
        val fp1 = McpClientManager.tokenFingerprint(token)
        val fp2 = McpClientManager.tokenFingerprint(token)
        assertEquals(fp1, fp2)
    }

    @Test
    fun tokenFingerprint_format() {
        val token = "abc"
        val result = McpClientManager.tokenFingerprint(token)
        assertTrue(result.contains(":"))
        val parts = result.split(":")
        assertEquals(2, parts.size)
        assertEquals("3", parts[0]) // length
        assertEquals(64, parts[1].length) // SHA-256 hex
    }

    // MARK: - Content Serialization

    @Test
    fun serializeToolContent_null_returnsPlaceholder() {
        val result = McpClientManager.serializeToolContent(null)
        assertEquals("(Tool completed with no output)", result)
    }

    @Test
    fun serializeToolContent_emptyArray_returnsPlaceholder() {
        val result = McpClientManager.serializeToolContent(JsonArray())
        assertEquals("(Tool completed with no output)", result)
    }

    @Test
    fun serializeToolContent_textPart() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse("""{"type":"text","text":"Hello world"}""").asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("Hello world", result)
    }

    @Test
    fun serializeToolContent_imagePart() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse("""{"type":"image","mimeType":"image/png","data":"abc123"}""").asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("[Image result: image/png, 6 base64 chars]", result)
    }

    @Test
    fun serializeToolContent_audioPart() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse("""{"type":"audio","mimeType":"audio/mpeg","data":"xyz"}""").asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("[Audio result: audio/mpeg, 3 base64 chars]", result)
    }

    @Test
    fun serializeToolContent_resourcePart_withUriAndText() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse(
                    """{"type":"resource","resource":{"uri":"file:///test.txt","text":"content here"}}"""
                ).asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("[Resource: file:///test.txt]\ncontent here", result)
    }

    @Test
    fun serializeToolContent_resourcePart_textOnly() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse("""{"type":"resource","resource":{"text":"just text"}}""").asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("just text", result)
    }

    @Test
    fun serializeToolContent_resourceLinkPart() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse(
                    """{"type":"resource_link","uri":"https://example.com","name":"Example"}"""
                ).asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("[Example](https://example.com)", result)
    }

    @Test
    fun serializeToolContent_multipleParts_joinedByDoubleNewline() {
        val content = JsonArray().apply {
            add(JsonParser().parse("""{"type":"text","text":"Part 1"}""").asJsonObject)
            add(JsonParser().parse("""{"type":"text","text":"Part 2"}""").asJsonObject)
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("Part 1\n\nPart 2", result)
    }

    @Test
    fun serializeToolContent_emptyTextParts_filtered() {
        val content = JsonArray().apply {
            add(JsonParser().parse("""{"type":"text","text":""}""").asJsonObject)
            add(JsonParser().parse("""{"type":"text","text":"Only this"}""").asJsonObject)
        }
        val result = McpClientManager.serializeToolContent(content)
        assertEquals("Only this", result)
    }

    @Test
    fun serializeToolContent_unknownType_fallsBackToJson() {
        val content = JsonArray().apply {
            add(
                JsonParser().parse("""{"type":"custom","field":"value"}""").asJsonObject
            )
        }
        val result = McpClientManager.serializeToolContent(content)
        assertTrue(result.contains("\"field\":\"value\""))
        assertTrue(result.contains("\"type\":\"custom\""))
    }

    // MARK: - SSE Data Extraction

    @Test
    fun extractSseData_singleFrame() {
        val manager = createTestManager()
        val body = """
            data: {"jsonrpc":"2.0","id":1,"result":{"tools":[]}}
            
        """.trimIndent()
        val result = manager.extractSseData(body)
        assertTrue(result.contains("\"jsonrpc\":\"2.0\""))
        assertTrue(result.contains("\"tools\":[]"))
    }

    @Test
    fun extractSseData_multipleFrames_returnsFirstValid() {
        val manager = createTestManager()
        val body = """
            data: {"jsonrpc":"2.0","method":"notification"}
            
            data: {"jsonrpc":"2.0","id":1,"result":{"tools":[]}}
            
        """.trimIndent()
        val result = manager.extractSseData(body)
        // Returns the FIRST frame that parses as JSON-RPC (the notification).
        assertTrue(result.contains("\"method\":\"notification\""))
    }

    @Test
    fun extractSseData_noValidJson_returnsOriginal() {
        val manager = createTestManager()
        val body = "data: not json\n\n"
        val result = manager.extractSseData(body)
        assertEquals(body, result)
    }

    private fun createTestManager(): McpClientManager {
        // Minimal stub — extractSseData doesn't touch DAO or SecretStore.
        val dao = mockk<es.zombielawng.nom.homeandi.data.local.McpServerDao>(relaxed = true)
        val secretStore = mockk<es.zombielawng.nom.homeandi.data.security.SecretStore>(relaxed = true)
        return McpClientManager(dao, secretStore)
    }
}

private inline fun <reified T> mockk(relaxed: Boolean = false): T =
    io.mockk.mockk(relaxed = relaxed)