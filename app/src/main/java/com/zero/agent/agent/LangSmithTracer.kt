package com.zero.agent.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Lightweight native Kotlin REST tracer compatible with LangSmith (api.smith.langchain.com/runs).
 * Non-blocking fire-and-forget; silently skips when no LangSmith API key is configured.
 */
object LangSmithTracer {

    private const val ENDPOINT = "https://api.smith.langchain.com/runs"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun newRunId(): String = UUID.randomUUID().toString()

    fun nowIsoUtc(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    fun logChainRun(
        apiKey: String,
        project: String,
        runId: String,
        name: String,
        startTime: String,
        endTime: String,
        inputs: JSONObject,
        outputs: JSONObject? = null,
        error: String? = null
    ) {
        if (apiKey.isBlank()) return
        val body = JSONObject().apply {
            put("id", runId)
            put("name", name)
            put("run_type", "chain")
            put("session_name", project.ifBlank { "zero-agent" })
            put("start_time", startTime)
            put("end_time", endTime)
            put("inputs", inputs)
            if (outputs != null) put("outputs", outputs)
            if (!error.isNullOrBlank()) put("error", error)
            put("tags", JSONArray().put("zero-android").put("langgraph-kt"))
        }
        postAsync(apiKey, body)
    }

    fun logLlmRun(
        apiKey: String,
        project: String,
        parentRunId: String,
        model: String,
        startTime: String,
        endTime: String,
        messages: JSONArray,
        assistantReply: String,
        error: String? = null
    ) {
        if (apiKey.isBlank()) return
        val body = JSONObject().apply {
            put("id", newRunId())
            put("parent_run_id", parentRunId)
            put("name", model)
            put("run_type", "llm")
            put("session_name", project.ifBlank { "zero-agent" })
            put("start_time", startTime)
            put("end_time", endTime)
            put("inputs", JSONObject().put("messages", messages))
            put(
                "outputs",
                JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject().put("role", "assistant").put("content", assistantReply)
                        )
                    )
                )
            )
            if (!error.isNullOrBlank()) put("error", error)
        }
        postAsync(apiKey, body)
    }

    fun logToolRun(
        apiKey: String,
        project: String,
        parentRunId: String,
        toolName: String,
        startTime: String,
        endTime: String,
        args: JSONObject,
        result: JSONObject,
        error: String? = null
    ) {
        if (apiKey.isBlank()) return
        val body = JSONObject().apply {
            put("id", newRunId())
            put("parent_run_id", parentRunId)
            put("name", toolName)
            put("run_type", "tool")
            put("session_name", project.ifBlank { "zero-agent" })
            put("start_time", startTime)
            put("end_time", endTime)
            put("inputs", args)
            put("outputs", result)
            if (!error.isNullOrBlank()) put("error", error)
        }
        postAsync(apiKey, body)
    }

    private fun postAsync(apiKey: String, payload: JSONObject) {
        scope.launch {
            runCatching {
                val req = Request.Builder()
                    .url(ENDPOINT)
                    .header("x-api-key", apiKey.trim())
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().close()
            }
        }
    }
}
