package io.github.ethanbird.senseime.brain.runtime

import android.content.Context
import io.github.ethanbird.senseime.brain.api.*
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** A fixed user-authored GET. No model, editor data, arbitrary headers, redirects or scripting. */
data class ApiShortcut(
    val id: String,
    val name: String,
    val key: Char,
    val url: String,
    val path: String,
    val format: String,
    val auth: ActionSkillAuthMode,
) {
    val uri = URI(url)
    init {
        require(id.matches(Regex("api-[a-f0-9-]{36}")) && key in 'a'..'z')
        require(name.isNotBlank() && name.length <= 24)
        require(url.length <= 2048 && uri.scheme == "https" && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawFragment == null && uri.host.length <= 120)
        require(path.length <= 256 && path.split('.').all { it.matches(Regex("[a-zA-Z0-9_-]{1,64}")) })
        require(format.length <= 200 && format.contains("{值}"))
    }

    fun credential(): ActionCredentialRef? = if (auth == ActionSkillAuthMode.NONE) null else
        ActionCredentialRef(id, auth, "X-API-Key".takeIf { auth == ActionSkillAuthMode.API_KEY_HEADER })

    internal fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("key", key.toString())
        .put("url", url).put("path", path).put("format", format).put("auth", auth.name)

    fun extract(document: String): String {
        var field: Any = JSONTokener(document).nextValue()
        path.split('.').forEach { segment ->
            field = when (val current = field) {
                is JSONObject -> current.get(segment)
                is JSONArray -> current.get(segment.toInt())
                else -> error("字段路径未命中")
            }
        }
        require(field is String || field is Number || field is Boolean)
        return field.toString().also { require(it.isNotBlank() && it.length <= 120) }
    }

    /** Return field names only. A trial never writes a response or the token to action history. */
    fun discover(material: ActionCredentialMaterial?, loader: ActionHttpLoader = HttpsActionHttpLoader()): List<String> {
        require(material?.ref == credential())
        val json = JSONTokener(loader.get(url, material?.requestHeaders().orEmpty())).nextValue()
        val paths = mutableListOf<String>()
        val namePattern = Regex("[a-zA-Z0-9_-]{1,64}")
        var visited = 0
        fun visit(node: Any?, name: String, depth: Int) {
            if (++visited > 192 || depth > 7 || paths.size >= 40 || name.length > 256) return
            fun child(key: String) = if (name.isEmpty()) key else "$name.$key"
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext() && visited < 192 && paths.size < 40) {
                        val k = keys.next()
                        if (namePattern.matches(k)) visit(node.opt(k), child(k), depth + 1)
                    }
                }
                is JSONArray -> for (i in 0 until minOf(node.length(), 3)) visit(node.opt(i), child(i.toString()), depth + 1)
                is String, is Number, is Boolean -> if (name.isNotEmpty() && node.toString().length in 1..120) paths.add(name)
            }
        }
        visit(json, "", 0)
        return paths
    }

    fun request(requestId: String, material: ActionCredentialMaterial?, loader: ActionHttpLoader = HttpsActionHttpLoader()): ActionSkillResult {
        require(material?.ref == credential())
        require(uri.host.none { it.isWhitespace() })
        val doc = loader.get(url, material?.requestHeaders().orEmpty())
        val value = extract(doc)
        val text = format.replace("{值}", value)
        return ActionSkillResult(requestId, id, name, value, uri.host, text, uri.host,
            "https://" + uri.host, System.currentTimeMillis())
    }

    companion object {
        fun from(obj: JSONObject) = ApiShortcut(obj.getString("id"), obj.getString("name"), obj.getString("key").single(),
            obj.getString("url"), obj.getString("path"), obj.getString("format"), ActionSkillAuthMode.valueOf(obj.getString("auth")))
    }
}

class ApiShortcuts(context: Context) {
    private val store = ActionSkillSettingsStore(context)
    private val vault = AndroidActionCredentialVault(context)
    private val history = ActionHistoryStore(context)
    fun list(): List<ApiShortcut> = store.shortcuts()
    fun save(item: ApiShortcut, secret: CharArray) {
        val ref = item.credential()
        try {
            if (ref != null) vault.store(ref, secret).getOrThrow()
            try { store.putShortcut(item) } catch (failure: Throwable) {
                if (ref != null) vault.revoke(ref.handle)
                throw failure
            }
        } finally { secret.fill(0.toChar()) }
    }
    fun remove(id: String) {
        store.removeShortcut(id)?.credential()?.let { vault.revoke(it.handle).getOrThrow() }
    }
    fun run(item: ApiShortcut, requestId: String): ActionSkillResult {
        check(list().any { it == item })
        history.appendStarted(ActionSkillInvocation(requestId, item.id), System.currentTimeMillis()).getOrThrow()
        val result = runCatching {
            val ref = item.credential()
            val credential = ref?.let { vault.lease(it).getOrThrow() }
            credential.use { item.request(requestId, it) }
        }.onFailure {
            history.appendFailed(requestId, item.id, IllegalStateException("API request failed"), System.currentTimeMillis())
        }.getOrThrow()
        history.appendSucceeded(result).getOrThrow()
        return result
    }
}
