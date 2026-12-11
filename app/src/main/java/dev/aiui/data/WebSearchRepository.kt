package dev.aiui.data

import dev.aiui.llm.LenientJson
import dev.aiui.llm.LlmException
import dev.aiui.llm.LlmTool
import dev.aiui.llm.ToolCall
import dev.aiui.llm.ToolOutput
import dev.aiui.llm.fetch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

class WebSearchRepository(
    private val http: OkHttpClient,
    private val prefs: PrefsRepository,
) {
    suspend fun run(call: ToolCall): ToolOutput = when (call.name) {
        SEARCH -> search(call.arguments)
        else -> ToolOutput("There is no tool named ${call.name}.", isError = true)
    }

    private suspend fun search(arguments: JsonObject): ToolOutput {
        val query = (arguments["query"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) return ToolOutput("Give a search query.", isError = true)
        val key = prefs.revealBraveApiKey()
            ?: return ToolOutput("Web search is not configured.", isError = true)
        val encoded = URLEncoder.encode(query, "UTF-8")
        val request = Request.Builder()
            .url("https://api.search.brave.com/res/v1/web/search?q=$encoded&count=5")
            .header("X-Subscription-Token", key)
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            val body = http.fetch(request) { it.body.string() }
            parseResults(query, body)
        } catch (e: LlmException) {
            ToolOutput("Search failed: ${e.message}", isError = true)
        } catch (e: Exception) {
            ToolOutput("Search failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    private fun parseResults(query: String, json: String): ToolOutput {
        val root = runCatching { LenientJson.parseToJsonElement(json).jsonObject }.getOrNull()
            ?: return ToolOutput("Couldn't parse search results.", isError = true)
        val results = runCatching {
            root["web"]?.jsonObject?.get("results")?.jsonArray
        }.getOrNull().orEmpty()
        if (results.isEmpty()) return ToolOutput("No results found for \"$query\".")
        val sb = StringBuilder("Search results for \"$query\":\n\n")
        results.take(5).forEachIndexed { i, element ->
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return@forEachIndexed
            val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            sb.appendLine("${i + 1}. $title")
            if (url.isNotBlank()) sb.appendLine("   $url")
            if (desc.isNotBlank()) sb.appendLine("   $desc")
            sb.appendLine()
        }
        return ToolOutput(sb.toString().trimEnd())
    }

    companion object {
        const val SEARCH = "web_search"
        private const val SCHEMA = """{"type":"object","properties":{"query":{"type":"string","description":"The search query."}},"required":["query"]}"""

        val tool = LlmTool(
            name = SEARCH,
            description = "Search the web for current information: recent events, prices, documentation, " +
                "news, or anything that may have changed since your training. Returns titles, URLs and " +
                "snippets from the top results. Use whenever the user asks about something time-sensitive " +
                "or when you are not confident your knowledge is still accurate.",
            parameters = LenientJson.parseToJsonElement(SCHEMA).jsonObject,
        )
    }
}
