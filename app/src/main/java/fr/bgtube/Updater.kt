package fr.bgtube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Mises à jour depuis le GitHub du projet (release « latest » publiée par la CI).
 * - Le numéro de version est lu dans le nom de la release (« Arpège v0.N »).
 * - L'APK téléchargé est vérifié avec l'empreinte SHA-256 publiée dans la release.
 * - Android vérifie en plus la signature : seule une version signée avec la clé d'Arpège peut s'installer.
 */
object Updater {
    data class Release(val version: Int, val name: String, val apkUrl: String, val sizeBytes: Long, val sha256: String?)

    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000

    fun currentVersion(ctx: Context): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
    }.getOrDefault(0L)

    /** Vérification automatique au plus toutes les 6 h. */
    fun shouldAutoCheck(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
        return System.currentTimeMillis() - prefs.getLong("lastCheck", 0L) > CHECK_EVERY_MS
    }

    fun wasDismissed(ctx: Context, version: Int) =
        ctx.getSharedPreferences("update", Context.MODE_PRIVATE).getInt("dismissed", 0) >= version

    fun dismiss(ctx: Context, version: Int) {
        ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit().putInt("dismissed", version).apply()
    }

    /** Dernière version publiée, ou null si rien de plus récent / pas de réseau. */
    suspend fun newerRelease(ctx: Context): Release? = withContext(Dispatchers.IO) {
        ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit()
            .putLong("lastCheck", System.currentTimeMillis()).apply()
        val req = okhttp3.Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/tags/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Arpege-app")
            .build()
        val release = OkDownloader.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("GitHub a répondu ${r.code}")
            val o = JSONObject(r.body?.string() ?: throw IOException("réponse vide"))
            val name = o.optString("name")
            val version = Regex("""v0\.(\d+)""").find(name)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@use null
            val assets = o.optJSONArray("assets") ?: return@use null
            val list = (0 until assets.length()).map { assets.getJSONObject(it) }
            val apk = list.firstOrNull { it.optString("name") == "Arpege.apk" }
                ?: list.firstOrNull { it.optString("name").endsWith(".apk") } ?: return@use null
            Release(
                version = version,
                name = name,
                apkUrl = apk.getString("browser_download_url"),
                sizeBytes = apk.optLong("size"),
                sha256 = Regex("[0-9a-f]{64}").find(o.optString("body"))?.value,
            )
        }
        release?.takeIf { it.version > currentVersion(ctx) }
    }

    /** Télécharge l'APK (progression 0..1) et vérifie son empreinte. */
    suspend fun download(ctx: Context, rel: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // anciennes mises à jour
        val file = File(dir, "Arpege-v0.${rel.version}.apk")
        val req = okhttp3.Request.Builder().url(rel.apkUrl).header("User-Agent", "Arpege-app").build()
        val digest = MessageDigest.getInstance("SHA-256")
        OkDownloader.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("téléchargement refusé (${r.code})")
            val body = r.body ?: throw IOException("téléchargement vide")
            val total = body.contentLength().takeIf { it > 0 } ?: rel.sizeBytes
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (rel.sha256 != null && sha != rel.sha256) {
            file.delete()
            throw IOException("le fichier téléchargé ne correspond pas à l'empreinte publiée")
        }
        file
    }

    /** Lance l'installeur Android. Renvoie false s'il faut d'abord autoriser Arpège à installer. */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
