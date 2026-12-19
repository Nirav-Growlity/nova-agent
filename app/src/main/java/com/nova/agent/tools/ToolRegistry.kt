package com.nova.agent.tools

import com.anthropic.models.messages.Tool

/** Ordered set of tools. Order is fixed so the tools block stays byte-identical (cache hits). */
class ToolRegistry(tools: List<NovaTool>) {
    private val byName: Map<String, NovaTool> = tools.associateBy { it.name }
    val definitions: List<Tool> = tools.map { it.definition }

    operator fun get(name: String): NovaTool? = byName[name]
    val names: List<String> get() = byName.keys.toList()
}
