/*
 * Copyright (c) 2026 XMobile
 *
 * Проверка обновлений через GitHub API (последний релиз репозитория).
 *
 * Источник:
 * 1. GitHub API (brand.github.repo) — последний релиз репозитория:
 *      https://api.github.com/repos/<owner>/<repo>/releases/latest
 *    Извлекает tag_name и сравнивает через SemVer (major.minor.patch).
 *
 * URL задаётся в brands/<brand>/brand.properties; пустое значение = проверка выключена.
 *
 * ВАЖНО: если приложение установлено из Google Play или RuStore — проверка выключена,
 * так как эти магазины сами управляют обновлениями.
 */
package org.linphone.update

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import org.linphone.BuildConfig
import org.linphone.core.BrandConfig
import org.linphone.core.tools.Log

object AppUpdateChecker {
    private const val TAG = "[App Update Checker]"
    private const val TIMEOUT_MS = 10_000

    private const val PREFS = "xmobile_app_update"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_CHECK_VERSION_NAME = "last_check_version_name"
    private const val KEY_LAST_CHECK_APP_UPDATE_TIME = "last_check_app_update_time"
    private const val KEY_DISMISSED_VERSION_NAME = "dismissed_version_name"

    /** Не чаще одной проверки в 12 часов, чтобы не дёргать сервер на каждом запуске. */
    private const val CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L

    data class LatestVersion(
        val versionName: String,
        val sha256: String
    )

    /** SemVer-версия для сравнения (major.minor.patch). */
    data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int
    ) {
        /** Сравнить две SemVer версии. Возвращает: <0 если this < other, 0 если равны, >0 если this > other. */
        fun compareTo(other: SemVer): Int {
            return when {
                major != other.major -> Integer.compare(major, other.major)
                minor != other.minor -> Integer.compare(minor, other.minor)
                else -> Integer.compare(patch, other.patch)
            }
        }
    }

    /** Парсить semver из versionName (формат "1.0.0" или "v1.0.0"). */
    fun parseSemVer(versionName: String): SemVer? {
        val match = Regex("""(?:v|V)?(\d+)\.(\d+)\.(\d+)""").find(versionName.trim())
        return match?.let { m ->
            SemVer(
                major = m.groupValues[1].toIntOrNull() ?: 0,
                minor = m.groupValues[2].toIntOrNull() ?: 0,
                patch = m.groupValues[3].toIntOrNull() ?: 0
            )
        }
    }

    sealed class Result {
        /** github.repo не задан для бренда. */
        object Disabled : Result()

        /** Проверяли меньше 12 часов назад. */
        object TooSoon : Result()

        /** Опубликованная версия не новее установленной. */
        object UpToDate : Result()

        /** Пользователь просил больше не напоминать про эту версию. */
        object Dismissed : Result()

        data class UpdateAvailable(val latest: LatestVersion) : Result()

        data class Failed(val message: String) : Result()
    }

    fun isConfigured(): Boolean = BrandConfig.githubRepo.isNotBlank()

    /**
     * Проверка, установлено ли приложение из магазина (Google Play / RuStore).
     * Если да — нашу проверку обновлений нужно пропустить, так как магазины сами управляют обновлениями.
     */
    fun isInstalledFromStore(context: Context): Boolean {
        return try {
            val installer = context.packageManager.getInstallerPackageName(context.packageName)
            val knownStores = setOf(
                "com.android.vending",      // Google Play
                "com.google.android.feedback", // Google Play (через AccountManager)
                "ru.rustore",                // RuStore
                "ru.rustore.sdk",            // RuStore SDK
            )
            installer in knownStores
        } catch (e: Exception) {
            Log.w("$TAG Can't determine installer: $e")
            false
        }
    }

    /**
     * Найденное обновление, которое ещё не показали пользователю: проверка выполняется
     * в фоне при старте приложения и не зависит от того, открыт ли экран, а диалог показывает
     * MainActivity, когда активность появится.
     */
    @Volatile
    var pendingUpdate: LatestVersion? = null
        private set

    fun setPendingUpdate(latest: LatestVersion) {
        pendingUpdate = latest
    }

    /** Забрать найденное обновление (диалог показывается один раз на версию). */
    fun consumePendingUpdate(): LatestVersion? {
        val latest = pendingUpdate
        pendingUpdate = null
        return latest
    }

    /**
     * Проверка в фоне: вызывается при старте приложения, не блокирует его и не зависит от того,
     * открыт ли экран. Найденное обновление складывается в [pendingUpdate].
     *
     * Если приложение установлено из Google Play или RuStore — проверка пропускается,
     * так как магазины сами управляют обновлениями.
     */
    fun checkInBackground(context: Context) {
        if (isInstalledFromStore(context.applicationContext)) {
            Log.i("$TAG Installed from store, skipping update check")
            return
        }
        if (!isConfigured()) return
        val appContext = context.applicationContext
        Thread({
            when (val result = checkViaGitHubBlocking(appContext)) {
                is Result.UpdateAvailable -> {
                    Log.i("$TAG Update available: [${result.latest.versionName}]")
                    setPendingUpdate(result.latest)
                }
                is Result.Failed -> Log.i("$TAG GitHub check failed: ${result.message}")
                else -> Log.i("$TAG Update check result [$result]")
            }
        }, "xmobile-update-check").start()
    }

    private fun checkViaGitHubBlocking(context: Context): Result {
        return checkViaGitHub(context, force = false)
    }

    private fun dismissedVersionName(context: Context): String =
        prefs(context).getString(KEY_DISMISSED_VERSION_NAME, "") ?: ""

    fun rememberCheck(context: Context) {
        val appUpdateTime = installedAppUpdateTime(context)
        prefs(context).edit {
            putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            putString(KEY_LAST_CHECK_VERSION_NAME, BuildConfig.VERSION_NAME)
            putLong(KEY_LAST_CHECK_APP_UPDATE_TIME, appUpdateTime)
        }
    }

    private fun shouldCheckNow(context: Context): Boolean {
        val prefs = prefs(context)
        // После обновления/переустановки приложения проверяем снова, не дожидаясь 12 часов.
        // Сравниваем versionName и время установки APK: при тестах версия часто та же,
        // а APK пересобран заново.
        if (prefs.getString(KEY_LAST_CHECK_VERSION_NAME, null) != BuildConfig.VERSION_NAME) return true
        if (prefs.getLong(KEY_LAST_CHECK_APP_UPDATE_TIME, -1L) != installedAppUpdateTime(context)) return true
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L)
        return (System.currentTimeMillis() - lastCheck) >= CHECK_INTERVAL_MS
    }

    /** Время установки нашего APK — меняется при каждой переустановке. */
    private fun installedAppUpdateTime(context: Context): Long {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (e: Exception) {
            Log.w("$TAG Can't read package update time: $e")
            -1L
        }
    }

    // ─── GitHub API ────────────────────────────────────────────────────────────

    /** Проверка версии через GitHub API (последний релиз). */
    fun checkViaGitHub(
        context: Context,
        installedVersionName: String = BuildConfig.VERSION_NAME,
        force: Boolean = false
    ): Result {
        val repo = BrandConfig.githubRepo
        if (repo.isBlank()) {
            Log.i("$TAG github.repo not configured, skipping GitHub check")
            return Result.Disabled
        }

        if (!force && !shouldCheckNow(context)) {
            Log.i("$TAG Update was checked less than 12h ago, skipping")
            return Result.TooSoon
        }

        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val body = try {
            fetchGithub(apiUrl)
        } catch (e: Exception) {
            Log.w("$TAG Failed to fetch GitHub API [$apiUrl]: $e")
            return Result.Failed(e.toString())
        }
        rememberCheck(context)

        val latest = parseGithubRelease(body)
        if (latest == null) {
            Log.e("$TAG Can't parse GitHub release [$repo]")
            return Result.Failed("malformed GitHub release")
        }
        Log.i(
            "$TAG GitHub latest: [${latest.versionName}], " +
                "installed: [${BuildConfig.VERSION_NAME}]"
        )

        // Сравниваем версии напрямую: major.minor.patch
        val latestSemVer = parseSemVer(latest.versionName)
        val installedSemVer = parseSemVer(installedVersionName)
        Log.i(
            "$TAG SemVer comparison: latest=[${latestSemVer?.major}.${latestSemVer?.minor}.${latestSemVer?.patch}] " +
                "installed=[${installedSemVer?.major}.${installedSemVer?.minor}.${installedSemVer?.patch}]"
        )
        if (latestSemVer != null && installedSemVer != null) {
            val cmp = latestSemVer.compareTo(installedSemVer)
            Log.i("$TAG SemVer compare result: $cmp (<=0 means up-to-date)")
            if (cmp <= 0) {
                Log.i("$TAG Result: UpToDate (cmp=$cmp)")
                return Result.UpToDate
            }
            if (!force && isVersionDismissed(context, latest.versionName)) {
                Log.i("$TAG Version [${latest.versionName}] was dismissed by the user, not asking again")
                return Result.Dismissed
            }
            Log.i("$TAG Result: UpdateAvailable [${latest.versionName}]")
            return Result.UpdateAvailable(latest)
        }
        return Result.Failed("can't parse SemVer: latest=[${latest.versionName}] installed=[${BuildConfig.VERSION_NAME}]")
    }

    /** «Не напоминать про эту версию»: запоминаем versionName. */
    fun dismissVersion(context: Context, versionName: String) {
        prefs(context).edit { putString(KEY_DISMISSED_VERSION_NAME, versionName) }
        Log.i("$TAG User asked to skip version [$versionName]")
    }

    /** Проверить, была ли версия пропущена пользователем. */
    private fun isVersionDismissed(context: Context, versionName: String): Boolean {
        return dismissedVersionName(context) == versionName
    }

    private fun fetchGithub(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/vnd.github.v3+json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.connect()
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IllegalStateException("GitHub HTTP $code")
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Разбор JSON-ответа GitHub API (latest release). */
    private fun parseGithubRelease(json: String): LatestVersion? {
        return try {
            val root = JSONObject(json)
            val tagName = root.optString("tag_name", "")
            if (tagName.isEmpty()) return null

            LatestVersion(tagName, "")
        } catch (e: Exception) {
            Log.e("$TAG Failed to parse GitHub release JSON: $e")
            null
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
