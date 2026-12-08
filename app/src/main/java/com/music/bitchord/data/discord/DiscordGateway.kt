package com.music.bitchord.data.discord

import com.my.kizzy.gateway.DiscordWebSocket
import com.my.kizzy.gateway.entities.presence.Activity
import com.my.kizzy.gateway.entities.presence.Assets
import com.my.kizzy.gateway.entities.presence.Metadata
import com.my.kizzy.gateway.entities.presence.Presence
import com.my.kizzy.gateway.entities.presence.Timestamps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Compatibility adapter for the app's existing DiscordRPC JSON contract.
 *
 * The actual socket is the shared DiscordWebSocket implementation. It owns
 * reconnect backoff, heartbeat acknowledgement watchdogs, stale-socket
 * detection, and replay of the last activity after a new READY/RESUMED session.
 */
internal class DiscordGateway(private val accessToken: String) {
    private val socket = DiscordWebSocket(
        token = accessToken,
        os = "Android",
        browser = "Zotify Music",
        device = "Android",
    )

    suspend fun connect() = withContext(Dispatchers.IO) { socket.connect() }

    suspend fun setActivity(activity: JSONObject?, status: String = "online") {
        val presence = if (activity == null) {
            Presence(activities = emptyList(), status = status)
        } else {
            Presence(activities = listOf(activity.toActivity()), status = status)
        }
        socket.sendActivity(presence)
    }

    suspend fun close() = withContext(Dispatchers.IO) { socket.clearActivity() }

    suspend fun closeRPC() = withContext(Dispatchers.IO) { socket.close() }

    suspend fun wakeUp() = withContext(Dispatchers.IO) {
        socket.connect()
        socket.retryNow()
    }

    private fun JSONObject.toActivity(): Activity {
        fun string(name: String): String? = optString(name).takeIf { it.isNotBlank() }
        fun nullableInt(name: String): Int? = if (has(name) && !isNull(name)) optInt(name) else null
        val timestamps = optJSONObject("timestamps")?.let {
            Timestamps(
                start = it.longOrNull("start"),
                end = it.longOrNull("end"),
            )
        }
        val assets = optJSONObject("assets")?.let {
            Assets(
                largeImage = it.stringOrNull("large_image"),
                smallImage = it.stringOrNull("small_image"),
                largeText = it.stringOrNull("large_text"),
                smallText = it.stringOrNull("small_text"),
            )
        }
        val buttons = optJSONArray("buttons")?.toStringList()
        val metadata = optJSONObject("metadata")?.optJSONArray("button_urls")?.let {
            Metadata(buttonUrls = it.toStringList())
        }
        return Activity(
            name = string("name"),
            state = string("state"),
            stateUrl = string("state_url"),
            details = string("details"),
            detailsUrl = string("details_url"),
            type = nullableInt("type"),
            statusDisplayType = nullableInt("status_display_type"),
            timestamps = timestamps,
            assets = assets,
            buttons = buttons,
            metadata = metadata,
            applicationId = string("application_id"),
            syncId = string("sync_id"),
            url = string("url"),
        )
    }

    private fun JSONObject.stringOrNull(name: String): String? =
        optString(name).takeIf { it.isNotBlank() }

    private fun JSONObject.longOrNull(name: String): Long? =
        if (has(name) && !isNull(name)) optLong(name) else null

    private fun JSONArray.toStringList(): List<String?> =
        (0 until length()).map { index -> optString(index).takeIf { it.isNotBlank() } }
}
