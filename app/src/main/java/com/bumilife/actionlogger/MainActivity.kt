package com.bumilife.actionlogger

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumilife.actionlogger.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: AppListAdapter
    private val handler = Handler(Looper.getMainLooper())

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshQueueCount()
            handler.postDelayed(this, 2500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupAccessibilityCard()
        setupServerCard()
        setupPauseCard()
        setupAppListCard()

        // 15분마다 네트워크가 있으면 자동 전송 (WorkManager)
        UploadWorker.schedule(this)

        loadConfigToFields()
        loadApps()
        updateExcludedCount()
    }

    override fun onResume() {
        super.onResume()
        refreshAccessibilityStatus()
        refreshPauseSwitch()
        refreshQueueCount()
        handler.postDelayed(refreshRunnable, 2500)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
        saveConfigFromFields()
    }

    // ---------------------------------------------------------------- ① 접근성 권한

    private fun setupAccessibilityCard() {
        binding.btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (t: Throwable) {
                Toast.makeText(this, "접근성 설정을 열 수 없습니다: ${t.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, ActionLoggerService::class.java)
        val enabled = try {
            Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (_: Throwable) {
            null
        } ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val component = ComponentName.unflattenFromString(splitter.next())
            if (component != null && component == expected) return true
        }
        return false
    }

    private fun refreshAccessibilityStatus() {
        val enabled = isAccessibilityServiceEnabled()
        binding.tvAccessibilityStatus.text = if (enabled) {
            "접근성 서비스: 켜짐 ✅ — 이제 실행되는 모든 앱의 화면 전환·클릭을 기록합니다."
        } else {
            "접근성 서비스: 꺼짐 ❌ — 아래 버튼으로 설정에서 '행위 로거'를 켜 주세요."
        }
    }

    // ---------------------------------------------------------------- ② 서버 설정 + 지금 전송

    private fun setupServerCard() {
        binding.btnSaveConfig.setOnClickListener {
            saveConfigFromFields()
            binding.tvUploadStatus.text = "설정을 저장했습니다."
            Toast.makeText(this, "저장했습니다", Toast.LENGTH_SHORT).show()
        }

        binding.btnUploadNow.setOnClickListener {
            saveConfigFromFields()
            if (Prefs.getWorkerUrl(this).isBlank()) {
                binding.tvUploadStatus.text = "Worker URL을 먼저 입력하고 저장해 주세요."
                Toast.makeText(this, "Worker URL을 입력해 주세요", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnUploadNow.isEnabled = false
            binding.tvUploadStatus.text = "전송 중..."
            Thread {
                val result = LogUploader.uploadPending(applicationContext)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.btnUploadNow.isEnabled = true
                    binding.tvUploadStatus.text = result.message
                    Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    refreshQueueCount()
                }
            }.start()
        }
    }

    private fun loadConfigToFields() {
        binding.etWorkerUrl.setText(Prefs.getWorkerUrl(this))
        binding.etWorkerToken.setText(Prefs.getWorkerToken(this))
    }

    private fun saveConfigFromFields() {
        Prefs.setWorkerUrl(this, binding.etWorkerUrl.text?.toString().orEmpty())
        Prefs.setWorkerToken(this, binding.etWorkerToken.text?.toString().orEmpty())
    }

    // ---------------------------------------------------------------- ③ 일시정지 + 대기 로그 수

    private fun setupPauseCard() {
        binding.swPause.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setPaused(this, isChecked)
        }
    }

    private fun refreshPauseSwitch() {
        val paused = Prefs.isPaused(this)
        if (binding.swPause.isChecked != paused) {
            binding.swPause.setOnCheckedChangeListener(null)
            binding.swPause.isChecked = paused
            binding.swPause.setOnCheckedChangeListener { _, isChecked ->
                Prefs.setPaused(this, isChecked)
            }
        }
    }

    private fun refreshQueueCount() {
        Thread {
            val count = QueueStore.count(applicationContext)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.tvQueueCount.text = "대기 중인 로그: ${count}건"
            }
        }.start()
    }

    // ---------------------------------------------------------------- ④ 제외할 앱 선택 (블랙리스트)

    private fun setupAppListCard() {
        adapter = AppListAdapter { entry -> onAppToggled(entry) }
        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter
        binding.rvApps.isNestedScrollingEnabled = false

        binding.etSearchApps.doAfterTextChanged { text ->
            adapter.applyFilter(text?.toString().orEmpty())
        }

        binding.cbExcludeSystemUi.setOnCheckedChangeListener { _, isChecked ->
            val excluded = Prefs.getExcludedPackages(this).toMutableSet()
            if (isChecked) excluded.add(SystemUiPackages.SYSTEM_UI)
            else excluded.remove(SystemUiPackages.SYSTEM_UI)
            Prefs.setExcludedPackages(this, excluded)
            updateExcludedCount()
        }
    }

    private fun onAppToggled(entry: AppListAdapter.AppEntry) {
        val excluded = Prefs.getExcludedPackages(this).toMutableSet()
        if (entry.excluded) excluded.add(entry.pkg) else excluded.remove(entry.pkg)
        Prefs.setExcludedPackages(this, excluded)
        updateExcludedCount()
    }

    private fun updateExcludedCount() {
        val excluded = Prefs.getExcludedPackages(this)
        binding.tvSelectedCount.text = "제외된 앱: ${excluded.size}개 (기본은 모든 앱 기록)"
        if (binding.cbExcludeSystemUi.isChecked != excluded.contains(SystemUiPackages.SYSTEM_UI)) {
            binding.cbExcludeSystemUi.setOnCheckedChangeListener(null)
            binding.cbExcludeSystemUi.isChecked = excluded.contains(SystemUiPackages.SYSTEM_UI)
            binding.cbExcludeSystemUi.setOnCheckedChangeListener { _, isChecked ->
                val set = Prefs.getExcludedPackages(this).toMutableSet()
                if (isChecked) set.add(SystemUiPackages.SYSTEM_UI) else set.remove(SystemUiPackages.SYSTEM_UI)
                Prefs.setExcludedPackages(this, set)
                updateExcludedCount()
            }
        }
    }

    /** 런처에 아이콘이 있는 앱 목록을 백그라운드에서 불러온다. (<queries> 선언으로 Android 11+ 에서도 조회 가능) */
    private fun loadApps() {
        Thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos: List<ResolveInfo> = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            } catch (_: Throwable) {
                emptyList()
            }

            val excluded = Prefs.getExcludedPackages(applicationContext)
            val entries = resolveInfos
                .mapNotNull { ri ->
                    val activityInfo = ri.activityInfo ?: return@mapNotNull null
                    val pkg = activityInfo.packageName ?: return@mapNotNull null
                    if (pkg == packageName) return@mapNotNull null
                    val label = try {
                        ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                    } catch (_: Throwable) {
                        ""
                    }.ifEmpty { pkg }
                    AppListAdapter.AppEntry(label, pkg, excluded.contains(pkg))
                }
                .distinctBy { it.pkg }
                .sortedBy { it.label.lowercase() }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                adapter.submit(entries)
                adapter.applyFilter(binding.etSearchApps.text?.toString().orEmpty())
                binding.tvAppCount.text = "설치된 실행 앱 ${entries.size}개"
                updateExcludedCount()
            }
        }.start()
    }

    private object SystemUiPackages {
        const val SYSTEM_UI = "com.android.systemui"
    }
}
