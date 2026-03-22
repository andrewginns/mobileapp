package coredevices.ring.api

import coredevices.indexai.data.entity.ConversationMessageDocument
import coredevices.indexai.data.entity.MessageRole
import coredevices.ring.agent.FunctionDeclaration
import coredevices.ring.agent.FunctionDeclarationParameter
import coredevices.ring.agent.FunctionDeclarationParameters
import coredevices.ring.agent.ToolDeclaration
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenAiResponsesClientTest {
    @Test
    fun buildResponsesRequestBodyEncodesToolNamesAndSearchTool() {
        val requestBody = buildResponsesRequestBody(
            model = "gpt-5",
            input = "Buy milk",
            conversationHistory = listOf(
                ConversationMessageDocument(
                    role = MessageRole.assistant,
                    content = "Previous reply"
                )
            ),
            toolSpecs = listOf(
                ToolDeclaration(
                    function = FunctionDeclaration(
                        name = "notes.create_note",
                        description = "Create a note",
                        parameters = FunctionDeclarationParameters(
                            properties = mapOf(
                                "text" to FunctionDeclarationParameter(
                                    type = buildJsonObject { put("type", "string") },
                                    description = "Note content"
                                )
                            )
                        )
                    )
                )
            ),
            additionalContext = "Extra context",
            timezone = TimeZone.of("America/Los_Angeles"),
            searchMode = true
        )

        assertEquals("gpt-5", requestBody["model"]?.jsonPrimitive?.content)
        assertFalse(requestBody["store"]!!.jsonPrimitive.boolean)
        assertEquals("Extra context\nUser timezone: America/Los_Angeles", requestBody["instructions"]?.jsonPrimitive?.content)

        val tools = requestBody["tools"]!!.jsonArray
        assertEquals("web_search", tools[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("notes__create_note", tools[1].jsonObject["name"]?.jsonPrimitive?.content)

        val input = requestBody["input"]!!.jsonArray
        assertEquals("assistant", input[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("user", input[1].jsonObject["role"]?.jsonPrimitive?.content)
    }

    @Test
    fun parseResponsesRunResponseDecodesToolNames() {
        val response = parseResponsesRunResponse(
            """
            {
              "output": [
                {
                  "type": "message",
                  "role": "assistant",
                  "content": [
                    { "type": "output_text", "text": "Working on it." }
                  ]
                },
                {
                  "type": "function_call",
                  "call_id": "call_123",
                  "name": "notes__create_note",
                  "arguments": "{\"text\":\"Buy milk\"}"
                }
              ]
            }
            """.trimIndent()
        )

        assertTrue(response.success)
        val message = response.conversation.single()
        assertEquals("Working on it.", message.content!!.single().text)
        val toolCall = message.tool_calls!!.single()
        assertEquals("notes.create_note", toolCall.function!!.name)
        assertEquals("{\"text\":\"Buy milk\"}", toolCall.function!!.arguments)
    }
}
