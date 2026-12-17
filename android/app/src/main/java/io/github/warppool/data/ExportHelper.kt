package io.github.warppool.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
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
    private const val FILE_NAME = "warp_pool.yaml"

    fun writeToDownloads(context: Context, yamlText: String): Uri? {
        val bytes = yamlText.toByteArray(StandardCharsets.UTF_8)
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/"

        val existingUri = resolver.query(
            collection,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(FILE_NAME, relPath),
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
            put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
            put(MediaStore.Downloads.MIME_TYPE, "application/x-yaml")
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

    fun shareYamlFile(context: Context, yamlText: String) {
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val file = File(dir, FILE_NAME).apply { writeText(yamlText) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/yaml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Экспорт $FILE_NAME").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Serves YAML briefly on 127.0.0.1 and fires flclash/flclashx/clash install-config deep link.
     * Falls back to Share sheet if no compatible client handles the deep link.
     */
    fun oneTapImportFlClash(context: Context, yamlText: String, scope: CoroutineScope) {
        val payload = yamlText.toByteArray(StandardCharsets.UTF_8)
        scope.launch(Dispatchers.IO) {
            val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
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
            val uri = Uri.parse("flclash://install-config?url=$encodedUrl")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val packages = listOf("com.follow.clash", "com.follow.clashx")
            var launched = packages.any { pkg ->
                try {
                    context.startActivity(Intent(intent).setPackage(pkg))
                    true
                } catch (t: Throwable) {
                    android.util.Log.w("WarpPoolImport", "no handler in $pkg: $t")
                    false
                }
            }
            if (!launched) {
                try {
                    context.startActivity(Intent(intent))
                    launched = true
                } catch (_: Throwable) {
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
