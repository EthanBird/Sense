package io.github.ethanbird.senseime

import io.github.ethanbird.senseime.brain.api.ActionCredentialRef
import io.github.ethanbird.senseime.brain.api.ActionSkillAuthMode
import io.github.ethanbird.senseime.brain.runtime.HttpsActionHttpLoader
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** A bookmark is not a bot token. All outbound conversations are explicitly selected by the user. */
internal data class RemoteChannel(
    val id: String, val label: String, val profile: Int, val target: String, val owner: String,
) {
    init {
        require(id.matches(Regex("[0-9a-f-]{36}")) && label.isNotBlank() && label.length <= 48)
        require(profile in 0..2)
        if (profile == 0) {
            require(target.matches(Regex("oc_[a-zA-Z0-9_-]{4,120}")) && owner.isNotBlank())
        } else {
            require(validUsername(target))
        }
    }

    val ref get() = ActionCredentialRef("remote-$id", ActionSkillAuthMode.BEARER)
    val identity get() = if (profile == 0) "飞书 · …" + owner.takeLast(8) else "Telegram · 账号 $profile"
    fun encode() = JSONObject().put("id", id).put("label", label).put("profile", profile)
        .put("target", target).put("owner", owner)

    companion object {
        fun validUsername(value: String) = value.matches(Regex("[A-Za-z][A-Za-z0-9_]{4,31}"))
        fun read(row: JSONObject) = RemoteChannel(row.getString("id"), row.getString("label"),
            row.getInt("profile"), row.getString("target"), row.getString("owner"))
    }
}

internal object FeishuUserChat {
    private const val ROOT = "https://open.feishu.cn/open-apis"
    private val http = HttpsActionHttpLoader()
    private fun data(document: String): JSONObject {
        val json = JSONObject(document)
        check(json.getInt("code") == 0) { "Feishu ${json.getInt("code")}" }
        return json.getJSONObject("data")
    }

    fun who(headers: Map<String, String>): String =
        data(http.get("$ROOT/authen/v1/user_info", headers)).getString("open_id").also { require(it.startsWith("ou_")) }

    fun messages(channel: RemoteChannel, headers: Map<String, String>): String {
        require(channel.profile == 0)
        val response = data(http.get("$ROOT/im/v1/messages?container_id_type=chat&container_id=${channel.target}" +
            "&sort_type=ByCreateTimeDesc&page_size=20", headers))
        val rows = response.optJSONArray("items") ?: return "暂无消息"
        return buildString {
            for (i in rows.length() - 1 downTo 0) {
                val row = rows.getJSONObject(i)
                val sender = row.optJSONObject("sender")?.optString("id").orEmpty()
                val title = if (sender == channel.owner) "我" else "…${sender.takeLast(8)}"
                val content = if (row.optBoolean("deleted")) "已撤回" else runCatching {
                    JSONObject(row.getJSONObject("body").getString("content")).getString("text")
                }.getOrElse { "[${row.optString("msg_type", "非文本消息")}]" }
                val link = row.optString("parent_id").takeIf { it.isNotBlank() }?.let { " · 回复 #${it.takeLast(8)}" }.orEmpty()
                appendLine("$title · #${row.optString("message_id").takeLast(8)}$link")
                appendLine(content.take(4096))
                appendLine()
            }
        }.ifBlank { "暂无消息" }
    }

    /** No automatic retry: a timeout after transmitting a message is not proof of failure. */
    fun send(channel: RemoteChannel, headers: Map<String, String>, text: String, uuid: UUID): String {
        require(channel.profile == 0 && text.isNotBlank() && text.toByteArray().size <= 12000)
        val request = JSONObject().put("receive_id", channel.target).put("msg_type", "text")
            .put("content", JSONObject().put("text", text).toString()).put("uuid", uuid.toString())
        val connection = URL("$ROOT/im/v1/messages?receive_id_type=chat_id").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers.forEach(connection::setRequestProperty)
            val bytes = request.toString().toByteArray()
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            check(connection.responseCode in 200..299)
            val document = connection.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(4096)
                buildString {
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        require(length + n <= 131072)
                        append(buffer, 0, n)
                    }
                }
            }
            return data(document).getString("message_id")
        } finally { connection.disconnect() }
    }
}
