package com.kefi.player

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.ActivityResult
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@CapacitorPlugin(name = "Updater")
class UpdaterPlugin : Plugin() {

    private var downloadJob: Job? = null

    private val folder: File
        get() = File(context.cacheDir, "update")

    override fun load() {
        App.downloadScope.launch {
            folder.listFiles()?.filterNot(::isNewerSelf)?.forEach { it.delete() }
        }
    }

    override fun handleOnDestroy() {
        downloadJob?.cancel()
    }

    @PluginMethod
    fun fetchLatest(call: PluginCall) {
        val url = call.getString("url")
        if (url.isNullOrBlank()) {
            call.reject("A url is required")
            return
        }
        App.downloadScope.launch {
            try {
                val connection = open(url)
                try {
                    call.resolve(JSObject(connection.inputStream.bufferedReader().readText()))
                } finally {
                    connection.disconnect()
                }
            } catch (t: Throwable) {
                call.rejectWith("Could not check for updates: ${t.message}", t)
            }
        }
    }

    @PluginMethod
    fun canInstall(call: PluginCall) {
        call.resolve(JSObject().put("allowed", installsAllowed()))
    }

    @PluginMethod
    fun requestInstallPermission(call: PluginCall) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )
        try {
            startActivityForResult(call, intent, "onInstallPermission")
        } catch (t: Throwable) {
            call.rejectWith("Could not open the install settings: ${t.message}", t)
        }
    }

    @ActivityCallback
    private fun onInstallPermission(call: PluginCall?, @Suppress("UNUSED_PARAMETER") result: ActivityResult) {
        call?.resolve(JSObject().put("allowed", installsAllowed()))
    }

    @PluginMethod
    fun download(call: PluginCall) {
        val url = call.getString("url")
        val sha256 = call.getString("sha256")
        if (url.isNullOrBlank() || sha256 == null || !SHA256_PATTERN.matches(sha256)) {
            call.reject("A url and a sha256 are required")
            return
        }
        if (!installsAllowed()) {
            call.rejectWithoutPermission()
            return
        }
        downloadJob?.cancel()
        downloadJob = App.downloadScope.launch {
            try {
                val file = File(folder, "$sha256.apk")
                if (!file.exists()) fetch(url, sha256, file)
                if (!isNewerSelf(file)) {
                    file.delete()
                    throw IOException("The file is not a newer version of this app")
                }
                call.resolve()
            } catch (t: CancellationException) {
                call.reject("The download was cancelled")
                throw t
            } catch (t: Throwable) {
                call.rejectWith("Could not download the update: ${t.message}", t)
            }
        }
    }

    @PluginMethod
    fun cancel(call: PluginCall) {
        downloadJob?.cancel()
        call.resolve()
    }

    @PluginMethod
    fun install(call: PluginCall) {
        if (!installsAllowed()) {
            call.rejectWithoutPermission()
            return
        }
        val file = folder.listFiles()?.firstOrNull { it.extension == "apk" }
        if (file == null) {
            call.reject("There is no downloaded update")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            activity.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            call.resolve()
        } catch (t: Throwable) {
            call.rejectWith("Could not open the installer: ${t.message}", t)
        }
    }

    private suspend fun fetch(url: String, sha256: String, file: File) {
        folder.deleteRecursively()
        folder.mkdirs()
        val part = File(folder, "download.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(url)
        try {
            val total = connection.contentLengthLong
            var received = 0L
            var reported = 0
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        currentCoroutineContext().ensureActive()
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        val percent = if (total > 0) (received * 100 / total).toInt() else 0
                        if (percent != reported) {
                            reported = percent
                            notifyListeners("progress", JSObject().put("percent", percent))
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != sha256) {
            part.delete()
            throw IOException("The checksum does not match")
        }
        if (!part.renameTo(file)) throw IOException("The file could not be saved")
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "KefiPlayer")
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            throw IOException("HTTP $code")
        }
        return connection
    }

    private fun installsAllowed() =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    private fun isNewerSelf(file: File): Boolean {
        val manager = context.packageManager
        val candidate = manager.getPackageArchiveInfo(file.path, 0) ?: return false
        val installed = manager.getPackageInfo(context.packageName, 0)
        return candidate.packageName == context.packageName &&
            PackageInfoCompat.getLongVersionCode(candidate) > PackageInfoCompat.getLongVersionCode(installed)
    }

    private fun PluginCall.rejectWithoutPermission() {
        reject("Installing apps is not allowed", "permission")
    }

    private fun PluginCall.rejectWith(message: String, cause: Throwable) {
        reject(message, cause as? Exception ?: Exception(cause))
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
