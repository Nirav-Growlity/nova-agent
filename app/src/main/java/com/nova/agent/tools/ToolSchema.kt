package com.nova.agent.tools

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Tool

/** Builds strict tool definitions (additionalProperties=false, every property required). */
object ToolSchema {
    data class Property(val name: String, val schema: Map<String, Any>)

    fun string(name: String, description: String) =
        Property(name, mapOf("type" to "string", "description" to description))

    /** Ranges are checked in the tool's code: strict tools don't accept minimum/maximum. */
    fun integer(name: String, description: String) =
        Property(name, mapOf("type" to "integer", "description" to description))

    fun boolean(name: String, description: String) =
        Property(name, mapOf("type" to "boolean", "description" to description))

    fun strings(name: String, description: String) =
        Property(name, mapOf("type" to "array", "description" to description, "items" to mapOf("type" to "string")))

    fun enum(name: String, description: String, values: List<String>) =
        Property(name, mapOf("type" to "string", "description" to description, "enum" to values))

    /**
     * [strict]: Claude's input is guaranteed to fit the schema. A request may carry only a limited
     * number of strict tools, so newer ones go without; every tool checks its input in plan() anyway.
     */
    fun tool(name: String, description: String, vararg properties: Property, strict: Boolean = true): Tool {
        val props = Tool.InputSchema.Properties.builder().apply {
            properties.forEach { putAdditionalProperty(it.name, JsonValue.from(it.schema)) }
        }.build()
        return Tool.builder()
            .name(name)
            .description(description)
            .strict(strict)
            .inputSchema(
                Tool.InputSchema.builder()
                    .properties(props)
                    .required(properties.map { it.name })
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                    .build()
            )
            .build()
    }
}
