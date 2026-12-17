package io.github.warppool.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object ExportHelper {
    private const val TAG = "WarpPoolImport"
    private const val FILE_NAME = "warp_pool.yaml"
    private const val AWG_FILE_NAME = "warp_awg.conf"
    private const val FIXED_PORT = 18923

    fun writeToDownloads(context: Context, yamlText: String): Uri? =
        writeFileToDownloads(context, FILE_NAME, "application/x-yaml", yamlText)

    fun writeAmneziaConfToDownloads(context: Context, confText: String): Uri? =
        writeFileToDownloads(context, AWG_FILE_NAME, "text/plain", confText)

    fun writeFileToDownloads(context: Context, fileName: String, mimeType: String, content: String): Uri? {
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/"

        val existingUri = resolver.query(
            collection,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(fileName, relPath),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID))
                ContentUris.withAppendedId(collection, id)
            } else null
        }

        if (existingUri != null) {
            try {
                resolver.openFileDescriptor(existingUri, "rwt")?.use { pfd ->
                    ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }
                return existingUri
            } catch (_: SecurityException) {
                // Owned by previous install or another app; insert a fresh entry below
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val newUri = resolver.insert(collection, values) ?: return null
        resolver.openFileDescriptor(newUri, "w")?.use { pfd ->
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                out.write(bytes)
                out.flush()
            }
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(newUri, values, null, null)
        return newUri
    }

    fun shareYamlFile(context: Context, yamlText: String) =
        shareTextFile(context, FILE_NAME, "text/yaml", yamlText)

    fun shareAmneziaConf(context: Context, confText: String) =
        shareTextFile(context, AWG_FILE_NAME, "text/plain", confText)

    private fun shareTextFile(context: Context, fileName: String, mimeType: String, content: String) {
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName).apply { writeText(content) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Экспорт $fileName").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Serves YAML briefly on 127.0.0.1 using a fixed port (so FlClash keeps the same profile URL)
     * and launches FlClash / FlClashX explicitly to avoid Android 11+ resolveActivity visibility issues.
     */
    fun oneTapImportFlClash(context: Context, yamlText: String, scope: CoroutineScope) {
        val payload = yamlText.toByteArray(StandardCharsets.UTF_8)
        scope.launch(Dispatchers.IO) {
            val server = runCatching {
                ServerSocket(FIXED_PORT, 4, InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }
            }.getOrElse {
                Log.w(TAG, "Fixed port $FIXED_PORT busy, falling back to ephemeral port", it)
                ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
            }
            val port = server.localPort
            val serverJob = launch {
                runCatching {
                    server.soTimeout = 30_000
                    repeat(3) {
                        val sock = server.accept()
                        sock.use { s ->
                            val headers = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/yaml; charset=utf-8\r\n" +
                                "Content-Length: ${payload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            s.getOutputStream().apply {
                                write(headers.toByteArray(StandardCharsets.US_ASCII))
                                write(payload)
                                flush()
                            }
                        }
                    }
                }
                runCatching { server.close() }
            }

            val encodedUrl = URLEncoder.encode("http://127.0.0.1:$port/$FILE_NAME", "UTF-8")
            val explicitTargets = listOf(
                "com.follow.clash" to "flclash",
                "com.follow.clashx" to "flclashx"
            )
            var launched = false
            for ((pkg, scheme) in explicitTargets) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://install-config?url=$encodedUrl")).apply {
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(intent)
                    launched = true
                    break
                } catch (t: Throwable) {
                    Log.w(TAG, "Direct launch failed for $pkg ($scheme)", t)
                }
            }

            if (!launched) {
                val genericSchemes = listOf("flclash", "flclashx", "clash", "clashmeta")
                for (scheme in genericSchemes) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://install-config?url=$encodedUrl")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        context.startActivity(intent)
                        launched = true
                        break
                    } catch (t: Throwable) {
                        Log.w(TAG, "Generic launch failed for $scheme", t)
                    }
                }
            }

            if (!launched) {
                serverJob.cancel()
                runCatching { server.close() }
                launch(Dispatchers.Main) { shareYamlFile(context, yamlText) }
            } else {
                delay(30_000)
                serverJob.cancel()
                runCatching { server.close() }
            }
        }
    }
}
