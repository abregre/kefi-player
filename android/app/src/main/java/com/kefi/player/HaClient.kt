package com.kefi.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object HaClient {

    data class HaFolder(
        val id: String,
        val label: String,
    )

    data class ConnectionResult(
        val ok: Boolean,
        val haReachable: Boolean,
        val btConnected: Boolean,
        val state: String,
        val volume: Int,
        val maxVolume: Int,
        val error: String?,
    )

    data class HaStatus(
        val state: String,
        val btConnected: Boolean,
        val volume: Int,
        val maxVolume: Int,
        val timePos: Double?,
        val duration: Double?,
        val track: String?,
        val label: String?,
        val presets: List<HaFolder>,
    )

    data class SaveTrackResult(
        val saved: Boolean,
        val skipped: Boolean,
    )

    class HttpException(val statusCode: Int, message: String) : IOException(message)

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val SAVE_READ_TIMEOUT_MS = 120_000
    private const val ENTITY_MEDIA_PLAYER = "media_player.home_theater"
    private const val ENTITY_SENSOR = "sensor.music_player"

    suspend fun testConnection(haUrl: String, token: String): ConnectionResult =
        withContext(Dispatchers.IO) {
            val baseUrl = CastSettingsStore.normalizeHaUrl(haUrl)
            if (baseUrl.isEmpty()) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = false,
                    btConnected = false,
                    state = "unavailable",
                    volume = 0,
                    maxVolume = 0,
                    error = "Home Assistant URL is empty",
                )
            }

            val mpResponse = try {
                request("GET", "$baseUrl/api/states/$ENTITY_MEDIA_PLAYER", token, null, READ_TIMEOUT_MS)
            } catch (t: Throwable) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = false,
                    btConnected = false,
                    state = "unavailable",
                    volume = 0,
                    maxVolume = 0,
                    error = t.message ?: "Unable to reach Home Assistant",
                )
            }

            if (mpResponse.code !in 200..299) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = true,
                    btConnected = false,
                    state = "unavailable",
                    volume = 0,
                    maxVolume = 0,
                    error = formatHttpError(mpResponse.code, mpResponse.body),
                )
            }

            val mpState = runCatching {
                JSONObject(mpResponse.body).optString("state", "unavailable").lowercase(Locale.US)
            }.getOrDefault("unavailable")

            val sensorResponse = try {
                request("GET", "$baseUrl/api/states/$ENTITY_SENSOR", token, null, READ_TIMEOUT_MS)
            } catch (t: Throwable) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = true,
                    btConnected = false,
                    state = mpState,
                    volume = 0,
                    maxVolume = 0,
                    error = t.message ?: "Failed to read $ENTITY_SENSOR",
                )
            }

            if (sensorResponse.code !in 200..299) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = true,
                    btConnected = false,
                    state = mpState,
                    volume = 0,
                    maxVolume = 0,
                    error = formatHttpError(sensorResponse.code, sensorResponse.body),
                )
            }

            val status = try {
                parseStatus(JSONObject(sensorResponse.body))
            } catch (t: Throwable) {
                return@withContext ConnectionResult(
                    ok = false,
                    haReachable = true,
                    btConnected = false,
                    state = mpState,
                    volume = 0,
                    maxVolume = 0,
                    error = t.message ?: "Invalid response from $ENTITY_SENSOR",
                )
            }

            ConnectionResult(
                ok = true,
                haReachable = true,
                btConnected = status.btConnected,
                state = if (status.state != "unavailable") status.state else mpState,
                volume = status.volume,
                maxVolume = status.maxVolume,
                error = null,
            )
        }

    suspend fun getStatus(haUrl: String, token: String): HaStatus =
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val resp = request("GET", "$baseUrl/api/states/$ENTITY_SENSOR", token, null, READ_TIMEOUT_MS)
            ensureSuccess(resp)
            parseStatus(JSONObject(resp.body))
        }

    suspend fun refreshStatus(haUrl: String, token: String) {
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val body = JSONObject().put("entity_id", ENTITY_SENSOR).toString()
            val resp = request(
                "POST",
                "$baseUrl/api/services/homeassistant/update_entity",
                token,
                body,
                READ_TIMEOUT_MS,
            )
            ensureSuccess(resp)
        }
    }

    suspend fun playMedia(
        haUrl: String,
        token: String,
        url: String,
        title: String?,
        artist: String?,
    ) {
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val extra = JSONObject()
                .put("title", title.orEmpty())
                .put("artist", artist.orEmpty())
            val body = JSONObject()
                .put("entity_id", ENTITY_MEDIA_PLAYER)
                .put("media_content_id", url)
                .put("media_content_type", "music")
                .put("extra", extra)
                .toString()
            val resp = request(
                "POST",
                "$baseUrl/api/services/media_player/play_media",
                token,
                body,
                READ_TIMEOUT_MS,
            )
            ensureSuccess(resp)
        }
    }

    suspend fun pause(haUrl: String, token: String) {
        postMediaPlayerService(haUrl, token, "media_pause")
    }

    suspend fun play(haUrl: String, token: String) {
        postMediaPlayerService(haUrl, token, "media_play")
    }

    suspend fun stop(haUrl: String, token: String) {
        postMediaPlayerService(haUrl, token, "media_stop")
    }

    suspend fun seek(haUrl: String, token: String, seconds: Double) {
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val body = JSONObject()
                .put("entity_id", ENTITY_MEDIA_PLAYER)
                .put("seek_position", seconds)
                .toString()
            val resp = request(
                "POST",
                "$baseUrl/api/services/media_player/media_seek",
                token,
                body,
                READ_TIMEOUT_MS,
            )
            ensureSuccess(resp)
        }
    }

    suspend fun setVolumeLevel(haUrl: String, token: String, levelFloat: Float) {
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val clamped = levelFloat.coerceIn(0f, 1f).toDouble()
            val body = JSONObject()
                .put("entity_id", ENTITY_MEDIA_PLAYER)
                .put("volume_level", clamped)
                .toString()
            val resp = request(
                "POST",
                "$baseUrl/api/services/media_player/volume_set",
                token,
                body,
                READ_TIMEOUT_MS,
            )
            ensureSuccess(resp)
        }
    }

    suspend fun saveTrack(
        haUrl: String,
        token: String,
        streamUrl: String,
        filename: String,
        folder: String,
    ): SaveTrackResult = withContext(Dispatchers.IO) {
        val baseUrl = requireBaseUrl(haUrl)
        val body = JSONObject()
            .put("url", streamUrl)
            .put("filename", filename)
            .put("folder", folder)
            .toString()
        val resp = request(
            "POST",
            "$baseUrl/api/services/rest_command/music_save",
            token,
            body,
            SAVE_READ_TIMEOUT_MS,
        )
        ensureSuccess(resp)
        val trimmed = resp.body.trim()
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            val serviceResp = obj?.optJSONObject("service_response") ?: obj
            val skipped = serviceResp?.optBoolean("skipped", false) == true ||
                serviceResp?.optString("status", "").equals("skipped", ignoreCase = true) ||
                serviceResp?.optString("status", "").equals("exists", ignoreCase = true)
            if (skipped) {
                return@withContext SaveTrackResult(saved = false, skipped = true)
            }
        }
        SaveTrackResult(saved = true, skipped = false)
    }

    private suspend fun postMediaPlayerService(haUrl: String, token: String, service: String) {
        withContext(Dispatchers.IO) {
            val baseUrl = requireBaseUrl(haUrl)
            val body = JSONObject().put("entity_id", ENTITY_MEDIA_PLAYER).toString()
            val resp = request(
                "POST",
                "$baseUrl/api/services/media_player/$service",
                token,
                body,
                READ_TIMEOUT_MS,
            )
            ensureSuccess(resp)
        }
    }

    private fun parseStatus(json: JSONObject): HaStatus {
        val rawState = json.optString("state", "unavailable").lowercase(Locale.US)
        val state = when (rawState) {
            "playing", "paused", "idle", "unavailable" -> rawState
            "off", "standby" -> "idle"
            else -> "unavailable"
        }
        val attrs = json.optJSONObject("attributes") ?: JSONObject()
        val btConnected = attrs.optBoolean("bt_connected", false)
        val volume = attrs.optInt("volume", 0)
        val maxVolume = attrs.optInt("max_volume", 30)
        val timePos = if (attrs.has("time_pos") && !attrs.isNull("time_pos")) {
            attrs.optDouble("time_pos").takeIf { it.isFinite() }
        } else {
            null
        }
        val duration = if (attrs.has("duration") && !attrs.isNull("duration")) {
            attrs.optDouble("duration").takeIf { it.isFinite() }
        } else {
            null
        }
        val track = if (attrs.isNull("track")) {
            null
        } else {
            attrs.optString("track", "").takeIf { it.isNotBlank() }
        }
        val label = if (attrs.isNull("label")) {
            null
        } else {
            attrs.optString("label", "").takeIf { it.isNotBlank() }
        }

        val presets = ArrayList<HaFolder>()
        val presetsObj = attrs.optJSONObject("presets")
        if (presetsObj != null) {
            val keys = presetsObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = presetsObj.optJSONObject(id) ?: continue
                if (item.optString("type") != "playlist") continue
                val folderLabel = item.optString("label").takeIf { it.isNotBlank() } ?: id
                presets.add(HaFolder(id = id, label = folderLabel))
            }
        } else {
            val presetsArray = attrs.optJSONArray("presets")
            if (presetsArray != null) {
                for (i in 0 until presetsArray.length()) {
                    val item = presetsArray.optJSONObject(i) ?: continue
                    if (item.optString("type") != "playlist") continue
                    val id = item.optString("id").takeIf { it.isNotBlank() }
                        ?: item.optString("name").takeIf { it.isNotBlank() }
                        ?: item.optString("label").takeIf { it.isNotBlank() }
                        ?: continue
                    val folderLabel = item.optString("label").takeIf { it.isNotBlank() }
                        ?: item.optString("name").takeIf { it.isNotBlank() }
                        ?: id
                    presets.add(HaFolder(id = id, label = folderLabel))
                }
            }
        }

        return HaStatus(
            state = state,
            btConnected = btConnected,
            volume = volume,
            maxVolume = maxVolume,
            timePos = timePos,
            duration = duration,
            track = track,
            label = label,
            presets = presets,
        )
    }

    private fun requireBaseUrl(haUrl: String): String {
        val normalized = CastSettingsStore.normalizeHaUrl(haUrl)
        if (normalized.isEmpty()) throw IOException("Home Assistant URL is empty")
        return normalized
    }

    private data class HttpResponse(val code: Int, val body: String)

    private fun request(
        method: String,
        urlString: String,
        token: String,
        jsonBody: String?,
        readTimeoutMs: Int,
    ): HttpResponse {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("Accept", "application/json")
            val trimmedToken = token.trim()
            if (trimmedToken.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer $trimmedToken")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResponse(code, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun ensureSuccess(resp: HttpResponse) {
        if (resp.code !in 200..299) {
            throw HttpException(resp.code, formatHttpError(resp.code, resp.body))
        }
    }

    private fun formatHttpError(code: Int, body: String): String {
        val detail = runCatching {
            val trimmed = body.trim()
            if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optString("message").takeIf { it.isNotBlank() }
            } else {
                null
            }
        }.getOrNull() ?: body.trim().takeIf { it.isNotBlank() }?.take(160)
        return if (detail != null) "HTTP $code: $detail" else "HTTP $code"
    }
}
