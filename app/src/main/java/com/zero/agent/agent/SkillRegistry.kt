package com.zero.agent.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SkillToolMeta(
    val name: String,
    val category: String,
    val description: String,
    val requiresConfirmation: Boolean,
    val serverRequired: Boolean,
    val limitation: String?,
    val geminiDeclaration: JSONObject
)

class SkillRegistry(private val context: Context) {
    private val loadedCategories = linkedSetOf("screen", "agent")
    private val toolMetaMap = mutableMapOf<String, SkillToolMeta>()
    private var skillsIndexText: String = ""

    init {
        skillsIndexText = runCatching {
            context.assets.open("zero-skills/SKILLS.md").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        loadCategory("screen")
        loadCategory("agent")
    }

    fun getSkillsIndex(): String = skillsIndexText

    fun getLoadedCategories(): Set<String> = loadedCategories.toSet()

    fun loadCategory(category: String): String {
        val clean = category.trim().lowercase()
        val filePath = "zero-skills/tools/$clean.json"
        val raw = runCatching {
            context.assets.open(filePath).bufferedReader().use { it.readText() }
        }.getOrNull() ?: return "Skill category '$clean' not found."

        val arr = JSONArray(raw)
        val loadedNames = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val name = item.getString("name")
            val desc = item.optString("description", name)
            val params = item.optJSONObject("parameters") ?: JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject())
            }
            val requiresConfirm = item.optBoolean("requires_confirmation", false)
            val serverRequired = item.optBoolean("server_required", false)
            val limitation = if (item.has("android_limitation")) item.optString("android_limitation") else null

            // Clean Gemini functionDeclaration (no custom fields)
            val decl = JSONObject().apply {
                put("name", name)
                put("description", desc)
                put("parameters", params)
            }
            toolMetaMap[name] = SkillToolMeta(
                name = name,
                category = clean,
                description = desc,
                requiresConfirmation = requiresConfirm,
                serverRequired = serverRequired,
                limitation = limitation,
                geminiDeclaration = decl
            )
            loadedNames.add(name)
        }
        loadedCategories.add(clean)
        return "Loaded '$clean' (${loadedNames.size} tools): ${loadedNames.joinToString(", ")}"
    }

    fun getGeminiToolsArray(): JSONArray {
        val declarations = JSONArray()
        toolMetaMap.values.forEach { declarations.put(it.geminiDeclaration) }
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    fun getMeta(toolName: String): SkillToolMeta? = toolMetaMap[toolName]

    fun getOpenAiToolsArray(): JSONArray {
        val out = JSONArray()
        toolMetaMap.values.forEach { meta ->
            val rawParams = meta.geminiDeclaration.optJSONObject("parameters") ?: JSONObject()
            val normalizedParams = normalizeSchemaTypes(rawParams)
            out.put(JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", meta.name)
                    put("description", meta.description)
                    put("parameters", normalizedParams)
                })
            })
        }
        return out
    }

    private fun normalizeSchemaTypes(src: JSONObject): JSONObject {
        val dst = JSONObject()
        val keys = src.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = src.get(k)
            when {
                k == "type" && v is String -> dst.put(k, v.lowercase())
                v is JSONObject -> dst.put(k, normalizeSchemaTypes(v))
                v is JSONArray -> {
                    val arr = JSONArray()
                    for (i in 0 until v.length()) {
                        val item = v.get(i)
                        if (item is JSONObject) arr.put(normalizeSchemaTypes(item)) else arr.put(item)
                    }
                    dst.put(k, arr)
                }
                else -> dst.put(k, v)
            }
        }
        if (!dst.has("type")) dst.put("type", "object")
        if (!dst.has("properties")) dst.put("properties", JSONObject())
        return dst
    }
}
