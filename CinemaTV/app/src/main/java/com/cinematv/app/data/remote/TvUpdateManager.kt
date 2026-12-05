package com.cinematv.app.data.remote

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.cinematv.app.BuildConfig
import com.cinematv.app.data.model.TvVersionDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object TvUpdateManager {

    fun cleanupOldInstallers(context: Context) {
        runCatching {
            listOfNotNull(context.cacheDir, context.filesDir).forEach { dir ->
                dir.listFiles()?.forEach { file ->
                    if (file.name.startsWith("MovieVerse_TV_Update") && file.name.endsWith(".apk")) {
                        file.delete()
                    }
                }
            }
        }
    }

    suspend fun checkForUpdate(api: CinemaApiService = CinemaApiService.create()): TvVersionDto? {
        return withContext(Dispatchers.IO) {
            runCatching {
                val remote = api.getTvVersion()
                if (remote.versionCode > BuildConfig.VERSION_CODE) remote else null
            }.getOrNull()
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        update: TvVersionDto,
        onProgress: (Float) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            cleanupOldInstallers(context)
            val url = update.downloadUrl.ifBlank { update.fallbackUrl }
            require(url.isNotBlank()) { "No update URL available" }

            val client = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(90, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

            val req = Request.Builder().url(url).build()
            val resp = client.newCall(req).execute()
            if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")

            val body = resp.body ?: error("Empty response body")
            val totalBytes = body.contentLength()
            val outFile = File(context.cacheDir, "MovieVerse_TV_Update_${update.versionCode}.apk")

            body.byteStream().use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var readTotal = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        readTotal += n
                        if (totalBytes > 0L) {
                            withContext(Dispatchers.Main) {
                                onProgress((readTotal.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                    output.flush()
                }
            }

            withContext(Dispatchers.Main) {
                val contentUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "application/vnd.android.package-archive")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
                }
                context.startActivity(installIntent)
            }
        }
    }
}
