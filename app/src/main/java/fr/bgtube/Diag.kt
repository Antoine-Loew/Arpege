package fr.bgtube

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * « Terminaisons nerveuses » de l'app : chaque événement important (lecture, erreur, réseau perdu /
 * retrouvé, démarrage / arrêt du service…) est noté dans un petit journal sur le téléphone.
 * En cas de plantage, la trace est sauvegardée ; au lancement suivant on récupère aussi la raison
 * officielle d'arrêt donnée par Android (crash, gel, mémoire, tué par le système…).
 * Rien n'est envoyé nulle part : l'utilisateur peut copier / partager le rapport s'il le veut.
 */
object Diag {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val io = Executors.newSingleThreadExecutor()
    private var dir: File? = null
    private val clock = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT)

    private val journalFile get() = dir?.let { File(it, "journal.txt") }
    private val crashFile get() = dir?.let { File(it, "crash.txt") }

    fun init(ctx: Context) {
        dir = ctx.filesDir
        runCatching { journalFile?.takeIf { it.exists() }?.readLines()?.takeLast(MAX_LINES)?.let { lines.addAll(it) } }

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val text = buildString {
                    append(clock.format(Date())).append(" — plantage dans le fil « ").append(thread.name).append(" »\n")
                    append(sw.toString().lineSequence().take(60).joinToString("\n"))
                    append("\n\n--- 40 derniers événements ---\n")
                    synchronized(lines) { append(lines.takeLast(40).joinToString("\n")) }
                }
                crashFile?.writeText(text)
                journalFile?.writeText(synchronized(lines) { lines.joinToString("\n") } + "\n" +
                    clock.format(Date()) + " [CRASH] " + error.javaClass.simpleName + ": " + error.message)
            }
            previous?.uncaughtException(thread, error)
        }
        log("app", "démarrage v${appVersion(ctx)} (Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL})")
    }

    /** Note un événement. [tag] : catégorie courte (player, net, service, ui…). */
    fun log(tag: String, msg: String) {
        val line = "${clock.format(Date())} [$tag] $msg"
        val snapshot = synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
            lines.joinToString("\n")
        }
        val f = journalFile ?: return
        io.execute { runCatching { f.writeText(snapshot) } }
    }

    fun journal(): String = synchronized(lines) { lines.joinToString("\n") }

    fun lastCrash(): String? = runCatching { crashFile?.takeIf { it.exists() }?.readText() }.getOrNull()

    // ---- Raisons d'arrêt données par Android (Android 11+) ----

    @RequiresApi(30)
    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "fermée par l'app"
        ApplicationExitInfo.REASON_SIGNALED -> "tuée par le système (signal)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "manque de mémoire"
        ApplicationExitInfo.REASON_CRASH -> "PLANTAGE"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "PLANTAGE natif"
        ApplicationExitInfo.REASON_ANR -> "GEL (ne répondait plus)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "échec au démarrage"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission modifiée"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "trop de ressources (batterie/CPU)"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "arrêtée par l'utilisateur"
        ApplicationExitInfo.REASON_USER_STOPPED -> "forcée à l'arrêt"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dépendance arrêtée"
        ApplicationExitInfo.REASON_OTHER -> "autre (souvent : gestion mémoire/batterie du fabricant)"
        14 -> "gelée par le système (inactive)"
        15 -> "état de l'app modifié"
        16 -> "mise à jour de l'app"
        else -> "raison $r"
    }

    /** Arrêts « anormaux » : plantage, gel, ou tuée PENDANT que la musique jouait. */
    @RequiresApi(30)
    private fun isAbnormal(e: ApplicationExitInfo): Boolean = when (e.reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER ->
            e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE
        else -> false
    }

    @RequiresApi(30)
    private fun exits(ctx: Context): List<ApplicationExitInfo> = runCatching {
        ctx.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(ctx.packageName, 0, 8)
    }.getOrDefault(emptyList())

    @RequiresApi(30)
    private fun describe(e: ApplicationExitInfo): String {
        val where = if (e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE)
            "pendant l'utilisation / la lecture" else "en arrière-plan inactif"
        return "${clock.format(Date(e.timestamp))} — ${reasonName(e.reason)}, $where" +
            (e.description?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
    }

    /**
     * Arrêt anormal survenu depuis la dernière fois que l'utilisateur a vu le rapport, ou null.
     */
    fun unseenProblem(ctx: Context): String? {
        val prefs = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE)
        val seen = prefs.getLong("seen", 0L)
        val exit = if (Build.VERSION.SDK_INT >= 30) {
            exits(ctx).firstOrNull { it.timestamp > seen && isAbnormal(it) }?.let { describe(it) }
        } else null
        val crash = lastCrash()
        val crashTime = crashFile?.lastModified() ?: 0L
        return when {
            exit != null -> exit
            crash != null && crashTime > seen -> "plantage (voir le rapport)"
            else -> null
        }
    }

    fun markSeen(ctx: Context) {
        ctx.getSharedPreferences("diag", Context.MODE_PRIVATE).edit()
            .putLong("seen", System.currentTimeMillis()).apply()
    }

    /** Rapport complet à copier / partager. */
    fun report(ctx: Context): String = buildString {
        append("=== Rapport Arpège ===\n")
        append("Version ").append(appVersion(ctx)).append(" — Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(") — ")
            .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n\n")

        append("--- Derniers arrêts de l'app (selon Android) ---\n")
        if (Build.VERSION.SDK_INT >= 30) appendExits(ctx, this) else append("(Android 11+ requis)\n")

        append("\n--- Dernier plantage enregistré ---\n")
        append(lastCrash() ?: "(aucun)").append("\n\n")

        append("--- Journal (événements récents) ---\n")
        append(journal().lines().takeLast(150).joinToString("\n"))
    }

    @RequiresApi(30)
    private fun appendExits(ctx: Context, sb: StringBuilder) {
        val ex = exits(ctx)
        if (ex.isEmpty()) sb.append("(aucun)\n") else ex.forEach { sb.append(describe(it)).append('\n') }
        // Plantage natif : Android garde une « pierre tombale » (format binaire) ; on en extrait le lisible
        ex.firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE }?.let { crash ->
            runCatching {
                val bytes = crash.traceInputStream?.use { Importer.readLimited(it, 4 * 1024 * 1024) } ?: return@runCatching
                val strings = Regex("[\\x20-\\x7E]{5,}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }
                val useful = strings.filter { s ->
                    ".so" in s || "signal" in s.lowercase() || "abort" in s.lowercase() || "SIG" in s ||
                        "fr.bgtube" in s || "Java_" in s || "art::" in s || "Exception" in s
                }.distinct().take(45).toList()
                sb.append("\n--- Trace du dernier plantage natif (extrait) ---\n")
                sb.append(useful.joinToString("\n")).append('\n')
            }
        }
        ex.firstOrNull { it.reason == ApplicationExitInfo.REASON_ANR }?.let { anr ->
            runCatching {
                anr.traceInputStream?.bufferedReader()?.useLines { l ->
                    sb.append("\n--- Trace du dernier gel (début) ---\n")
                    sb.append(l.take(50).joinToString("\n")).append('\n')
                }
            }
        }
    }

    private fun appVersion(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: "?"
}
