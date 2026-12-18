package com.bumilife.actionlogger

import android.content.Context
import android.content.SharedPreferences

/**
 * 앱 설정 저장소 (SharedPreferences).
 * - worker_url / worker_token : Cloudflare Worker(/ingest) 접속 정보
 * - excluded_packages         : 기록에서 제외할 패키지명 집합 (블랙리스트, 기본값 없음 = 모든 앱 기록)
 * - collection_paused         : 수집 일시정지 여부
 */
object Prefs {
    private const val PREFS_NAME = "action_logger_prefs"

    const val KEY_WORKER_URL = "worker_url"
    const val KEY_WORKER_TOKEN = "worker_token"
    const val KEY_EXCLUDED_APPS = "excluded_packages"
    const val KEY_PAUSED = "collection_paused"

    @Volatile
    private var cached: SharedPreferences? = null

    fun get(context: Context): SharedPreferences =
        cached ?: synchronized(this) {
            cached ?: context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .also { cached = it }
        }

    fun getWorkerUrl(context: Context): String =
        get(context).getString(KEY_WORKER_URL, "")?.trim().orEmpty()

    fun setWorkerUrl(context: Context, url: String) {
        get(context).edit().putString(KEY_WORKER_URL, url.trim()).apply()
    }

    fun getWorkerToken(context: Context): String =
        get(context).getString(KEY_WORKER_TOKEN, "")?.trim().orEmpty()

    fun setWorkerToken(context: Context, token: String) {
        get(context).edit().putString(KEY_WORKER_TOKEN, token.trim()).apply()
    }

    /** 제외할 패키지명 집합의 복사본을 반환한다. (SharedPreferences 내부 Set을 직접 수정하지 않기 위함) */
    fun getExcludedPackages(context: Context): Set<String> =
        HashSet(get(context).getStringSet(KEY_EXCLUDED_APPS, emptySet()) ?: emptySet())

    fun setExcludedPackages(context: Context, packages: Set<String>) {
        get(context).edit().putStringSet(KEY_EXCLUDED_APPS, HashSet(packages)).apply()
    }

    fun isPaused(context: Context): Boolean = get(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, paused: Boolean) {
        get(context).edit().putBoolean(KEY_PAUSED, paused).apply()
    }
}
