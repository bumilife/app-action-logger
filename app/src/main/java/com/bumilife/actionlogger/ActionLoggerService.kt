package com.bumilife.actionlogger

import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * 접근성 서비스.
 * - 기본 동작: 실행되는 "모든 앱"의 TYPE_WINDOW_STATE_CHANGED(화면 전환)와 TYPE_VIEW_CLICKED(클릭)를 기록.
 * - SharedPreferences 의 제외 목록(excluded_packages, 블랙리스트)에 있는 패키지만 건너뛴다. 기본값은 비어 있음.
 * - 비밀번호 입력칸(isPassword == true)은 텍스트를 절대 수집하지 않고 "[PASSWORD]"로만 남긴다.
 * - 기록은 filesDir/queue.jsonl 에 한 줄씩 append 한다.
 */
class ActionLoggerService : AccessibilityService() {

    /** 서비스 인스턴스 내에서 마지막으로 본 액티비티/윈도우 클래스 (클릭 이벤트의 screen 값으로 사용) */
    @Volatile
    private var lastScreen: String = ""

    /** 마지막 window_change 중복 억제용 */
    private var lastWindowKey: String = ""
    private var lastWindowTs: Long = 0L

    /** 앱 라벨 캐시 (패키지명 -> 라벨) */
    private val labelCache = HashMap<String, String>()

    /** SharedPreferences 변경(제외 목록/일시정지) 시 즉시 반영하기 위한 캐시 */
    @Volatile
    private var excludedPackages: Set<String> = emptySet()

    @Volatile
    private var paused: Boolean = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_EXCLUDED_APPS || key == Prefs.KEY_PAUSED) {
            reloadPrefs()
        }
    }

    override fun onCreate() {
        super.onCreate()
        reloadPrefs()
        Prefs.get(this).registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        reloadPrefs()
    }

    override fun onDestroy() {
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }

    private fun reloadPrefs() {
        excludedPackages = Prefs.getExcludedPackages(this)
        paused = Prefs.isPaused(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            handleEvent(event)
        } catch (t: Throwable) {
            Log.w(TAG, "event handling failed", t)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_VIEW_CLICKED
        ) {
            return
        }

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty()) return

        // 자기 자신(이 앱)은 기록하지 않는다.
        if (pkg == packageName) return

        // 일시정지 상태면 기록하지 않는다.
        if (paused) return

        // 제외 목록(블랙리스트)에 있는 패키지면 기록하지 않는다. 기본값은 비어 있어 모든 앱을 기록한다.
        if (excludedPackages.contains(pkg)) return

        val cls = event.className?.toString().orEmpty()
        val source: AccessibilityNodeInfo? = event.source
        val isPassword = source?.isPassword == true

        val now = System.currentTimeMillis()
        val eventName: String
        val screen: String
        val target: String
        val text: String

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            eventName = "window_change"
            if (cls.isNotEmpty()) lastScreen = cls
            screen = if (cls.isNotEmpty()) cls else lastScreen
            target = cls
            text = ""
            // 같은 창에 대해 짧은 시간 안에 반복 발생하는 중복 이벤트는 버린다.
            val key = "$pkg|$screen"
            if (key == lastWindowKey && now - lastWindowTs < DUP_WINDOW_MS) return
            lastWindowKey = key
            lastWindowTs = now
        } else {
            eventName = "click"
            screen = lastScreen
            target = source?.viewIdResourceName?.takeIf { it.isNotBlank() }
                ?: source?.className?.toString()?.takeIf { it.isNotBlank() }
                ?: cls
            text = if (isPassword) {
                // 보안 규칙: 비밀번호 입력칸은 어떤 텍스트도 수집하지 않고 마스킹만 남긴다.
                MASKED_PASSWORD
            } else {
                extractClickText(event, source)
            }
        }

        val extra = JSONObject()
        if (cls.isNotEmpty()) extra.put("className", cls)
        if (isPassword) extra.put("password", true)

        val record = JSONObject()
            .put("ts", now)
            .put("pkg", pkg)
            .put("app", appLabel(pkg))
            .put("event", eventName)
            .put("screen", screen)
            .put("target", target)
            .put("text", text)
            .put("extra", extra)

        QueueStore.append(this, record.toString())
    }

    /** 클릭된 뷰의 텍스트(또는 contentDescription)를 최대 100자로 뽑는다. */
    private fun extractClickText(event: AccessibilityEvent, source: AccessibilityNodeInfo?): String {
        val candidates = listOf(
            source?.text?.toString(),
            source?.contentDescription?.toString(),
            event.text?.joinToString(" ") { it?.toString().orEmpty() }
        )
        for (candidate in candidates) {
            val s = candidate?.trim().orEmpty()
            if (s.isNotEmpty()) return truncate(s, MAX_TEXT_LEN)
        }
        return ""
    }

    private fun truncate(s: String, max: Int): String {
        return if (s.length <= max) s else s.substring(0, max)
    }

    private fun appLabel(pkg: String): String {
        synchronized(labelCache) {
            labelCache[pkg]?.let { return it }
        }
        val label = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifEmpty { pkg }
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        } catch (_: Throwable) {
            pkg
        }
        synchronized(labelCache) { labelCache[pkg] = label }
        return label
    }

    override fun onInterrupt() {
        // no-op
    }

    companion object {
        private const val TAG = "ActionLoggerService"
        private const val MAX_TEXT_LEN = 100
        private const val MASKED_PASSWORD = "[PASSWORD]"
        private const val DUP_WINDOW_MS = 250L
    }
}
