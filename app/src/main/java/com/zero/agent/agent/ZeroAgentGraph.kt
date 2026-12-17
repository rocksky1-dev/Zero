package com.zero.agent.agent

/**
 * LangGraph-inspired native Kotlin stateful agent graph.
 * Models explicit nodes and conditional transitions without bundling Python/JS runtimes.
 */
enum class AgentNode(val label: String) {
    PLAN("plan"),
    CALL_MODEL("call_model"),
    ROUTE("route"),
    SAFETY_GATE("safety_gate"),
    EXECUTE_TOOL("execute_tool"),
    OBSERVE("observe"),
    RESPOND("respond"),
    STOPPED("stopped")
}

data class AgentGraphState(
    val runId: String,
    val prompt: String,
    val provider: String,
    val model: String,
    val maxSteps: Int = 12,
    var step: Int = 0,
    var currentNode: AgentNode = AgentNode.PLAN,
    val trace: MutableList<String> = mutableListOf()
) {
    fun transition(to: AgentNode, note: String = "") {
        currentNode = to
        val entry = if (note.isBlank()) to.label else "${to.label}:$note"
        trace.add(entry)
    }
}
