package com.xray.wamcp

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream

/**
 * A stateless MCP server over Streamable HTTP (JSON responses, no SSE).
 * It answers only on POST /mcp/<token>; every other path gets 404, so the
 * token in the URL acts as the password.
 */
class McpHttpServer(
    private val context: Context,
    host: String?,
    port: Int,
    private val token: String,
) : NanoHTTPD(host, port) {

    private val tools = McpTools(context.applicationContext)

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri.trimEnd('/')
        if (path == "/health") return text(Response.Status.OK, "ok")
        if (path != "/mcp/$token") return text(Response.Status.NOT_FOUND, "Not found")

        return when (session.method) {
            Method.POST -> handlePost(session)
            // No server-initiated stream and no sessions: GET/DELETE are not offered.
            Method.GET, Method.DELETE -> text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
                .also { it.addHeader("Allow", "POST") }
            Method.OPTIONS -> text(Response.Status.NO_CONTENT, "")
            else -> text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
        }
    }

    private fun handlePost(session: IHTTPSession): Response {
        val body = try {
            readBody(session)
        } catch (e: Exception) {
            return json(Response.Status.BAD_REQUEST, rpcError(null, -32700, "Could not read body"))
        }
        val parsed = try {
            JSONTokener(body).nextValue()
        } catch (e: Exception) {
            return json(Response.Status.BAD_REQUEST, rpcError(null, -32700, "Parse error"))
        }

        return when (parsed) {
            is JSONObject -> {
                val resp = handleMessage(parsed)
                if (resp == null) accepted() else json(Response.Status.OK, resp)
            }
            is JSONArray -> {
                val out = JSONArray()
                for (i in 0 until parsed.length()) {
                    parsed.optJSONObject(i)?.let { m -> handleMessage(m)?.let { out.put(it) } }
                }
                if (out.length() == 0) accepted() else json(Response.Status.OK, out)
            }
            else -> json(Response.Status.BAD_REQUEST, rpcError(null, -32600, "Invalid request"))
        }
    }

    /** Returns the JSON-RPC response, or null for notifications and responses. */
    private fun handleMessage(msg: JSONObject): JSONObject? {
        if (!msg.has("method")) return null // a response from the client
        val id = if (msg.has("id")) msg.get("id") else null
        val method = msg.optString("method")
        val params = msg.optJSONObject("params") ?: JSONObject()
        if (id == null) return null // notification, e.g. notifications/initialized

        return try {
            when (method) {
                "initialize" -> rpcResult(id, initialize(params))
                "ping" -> rpcResult(id, JSONObject())
                "tools/list" -> rpcResult(id, JSONObject().put("tools", tools.list()))
                "tools/call" -> rpcResult(id, callTool(params))
                "resources/list" -> rpcResult(id, JSONObject().put("resources", JSONArray()))
                "prompts/list" -> rpcResult(id, JSONObject().put("prompts", JSONArray()))
                else -> rpcError(id, -32601, "Method not found: $method")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling $method", e)
            rpcError(id, -32603, "Internal error: ${e.message}")
        }
    }

    private fun initialize(params: JSONObject): JSONObject {
        val requested = params.optString("protocolVersion")
        val version = if (requested in SUPPORTED_VERSIONS) requested else SUPPORTED_VERSIONS.first()
        return JSONObject()
            .put("protocolVersion", version)
            .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
            .put("serverInfo", JSONObject().put("name", "whatsapp-phone-bridge").put("version", BuildConfigVersion))
            .put("instructions",
                "Reads the user's WhatsApp messages from their Android phone's notifications. " +
                    "New messages arrive from notifications. Older history is there if the user imported their WhatsApp " +
                    "backup (all chats, up to the time of that backup) or exported single chats into the bridge app. Muted chats are not captured. " +
                    "In imported history the user's own messages appear under their WhatsApp name. Times are in the phone's time zone. " +
                    "Before send_message, always show the user the exact text and recipient and get their OK.")
    }

    private fun callTool(params: JSONObject): JSONObject {
        val name = params.optString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        return try {
            val result = tools.call(name, args)
            JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text",
                    if (result is JSONObject) result.toString(2) else result.toString())))
                .put("isError", false)
        } catch (e: ToolError) {
            JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", e.message)))
                .put("isError", true)
        }
    }

    private fun readBody(session: IHTTPSession): String {
        val len = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0) return ""
        if (len > MAX_BODY) throw IllegalArgumentException("Body too large")
        val buf = ByteArray(len)
        var read = 0
        val input = session.inputStream
        while (read < len) {
            val r = input.read(buf, read, len - read)
            if (r < 0) break
            read += r
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun rpcResult(id: Any, result: JSONObject) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun rpcError(id: Any?, code: Int, message: String) =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun json(status: Response.Status, body: Any): Response {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        return newFixedLengthResponse(status, "application/json; charset=utf-8", ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    private fun text(status: Response.Status, body: String): Response {
        val bytes = body.toByteArray(Charsets.UTF_8)
        return newFixedLengthResponse(status, "text/plain; charset=utf-8", ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    private fun accepted() = newFixedLengthResponse(Response.Status.ACCEPTED, "text/plain", "")

    companion object {
        private const val TAG = "McpHttpServer"
        private const val MAX_BODY = 1_000_000
        private const val BuildConfigVersion = "1.0.0"
        val SUPPORTED_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")
    }
}
