package com.hsm.floatingtranslator

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.ArrayAdapter
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.nl.translate.TranslateLanguage
import com.hsm.floatingtranslator.databinding.ActivityMainBinding
import com.hsm.floatingtranslator.language.Languages
import com.hsm.floatingtranslator.translation.TranslationEngine
import com.hsm.floatingtranslator.translation.TranslationEngines
import com.hsm.floatingtranslator.util.AppPrefs
import com.hsm.floatingtranslator.util.TranslatorStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Setup screen: the two permissions (overlay + accessibility), source language, model download,
 * and showing / hiding the floating control. No screen-sharing consent is involved anymore.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var translationEngine: TranslationEngine

    private var modelCheckJob: Job? = null

    private val selectedLanguageTag: String
        get() = AppPrefs.getSourceLanguage(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        translationEngine = TranslationEngines.create(this)

        setupLanguageDropdown()
        binding.btnOverlayPermission.setOnClickListener {
            guard("오버레이 설정 열기") { openOverlaySettings() }
        }
        binding.btnAccessibilitySettings.setOnClickListener {
            guard("접근성 설정 열기") { openAccessibilitySettings() }
        }
        binding.btnDownloadModel.setOnClickListener {
            guard("모델 다운로드") { downloadModel() }
        }
        binding.btnToggleService.setOnClickListener {
            guard("번역 컨트롤 전환") { onToggleServiceClicked() }
        }

        observeServiceState()
        showLastCrashIfAny()
    }

    /**
     * 지난번에 앱이 꺼졌다면 원인 한 줄을 보여 줍니다. 사용자가 이 화면을 캐처해 보내면
     * 다음 수정에 바로 쓸 수 있습니다. 같은 오류로 두 번 이상 방해하지 않습니다.
     */
    private fun showLastCrashIfAny() {
        guard("오류 기록 표시") {
            val last = CrashRecorder.pending(this) ?: return@guard
            CrashRecorder.markShown(this)
            val snackbar = Snackbar.make(
                binding.root,
                getString(R.string.last_crash_notice, last),
                Snackbar.LENGTH_INDEFINITE
            )
            snackbar.setAction(R.string.last_crash_dismiss) {
                CrashRecorder.clear(this)
                snackbar.dismiss()
            }
            snackbar.show()
        }
    }

    override fun onResume() {
        super.onResume()
        guard("권한 상태 갱신") { updatePermissionRows() }
        guard("모델 상태 갱신") { refreshModelStatus() }
        guard("서비스 상태 갱신") { renderServiceState(TranslatorStatus.state.value) }
    }

    override fun onDestroy() {
        modelCheckJob?.cancel()
        runCatching { translationEngine.close() }
        super.onDestroy()
    }

    /** 화면 조작 하나가 예약을 내지 않고 앱이 깨지는 것을 막습니다. */
    private inline fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            android.util.Log.e("FloatingTranslator", "$what 실패", t)
        }
    }

    // ------------------------------------------------------------------ setup

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun setupLanguageDropdown() {
        val labels = Languages.options.map { getString(it.labelRes) }
        val adapter = ArrayAdapter(this, R.layout.item_dropdown, labels)
        binding.languageDropdown.setAdapter(adapter)
        binding.languageDropdown.setText(
            labels[Languages.indexOfTag(selectedLanguageTag)],
            false
        )
        binding.languageDropdown.setOnItemClickListener { _, _, position, _ ->
            guard("원본 언어 저장") {
                val option = Languages.options[position]
                AppPrefs.setSourceLanguage(this, option.translateTag)
                refreshModelStatus()
            }
        }
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TranslatorStatus.state.collect { state ->
                    guard("서비스 상태 표시") { renderServiceState(state) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ permissions

    private fun updatePermissionRows() {
        bindPermissionRow(
            granted = Settings.canDrawOverlays(this),
            dot = binding.dotOverlay,
            pill = binding.tvOverlayState,
            button = binding.btnOverlayPermission,
            grantedLabel = getString(R.string.overlay_granted),
            neededLabel = getString(R.string.overlay_needed),
            buttonLabel = getString(R.string.overlay_open_settings)
        )

        val accessibilityOn = isAccessibilityServiceEnabled()
        bindPermissionRow(
            granted = accessibilityOn,
            dot = binding.dotAccessibility,
            pill = binding.tvAccessibilityState,
            button = binding.btnAccessibilitySettings,
            grantedLabel = getString(R.string.accessibility_granted),
            neededLabel = getString(R.string.accessibility_needed),
            buttonLabel = getString(R.string.accessibility_open_settings)
        )
        // Sideloaded apps are often blocked by "restricted settings" on Android 13+.
        binding.tvAccessibilityHint.visibility = if (accessibilityOn) View.GONE else View.VISIBLE
    }

    private fun bindPermissionRow(
        granted: Boolean,
        dot: View,
        pill: android.widget.TextView,
        button: com.google.android.material.button.MaterialButton,
        grantedLabel: String,
        neededLabel: String,
        buttonLabel: String
    ) {
        dot.setBackgroundResource(if (granted) R.drawable.bg_dot_ok else R.drawable.bg_dot_need)
        pill.text = if (granted) grantedLabel else neededLabel
        pill.setBackgroundResource(if (granted) R.drawable.bg_pill_ok else R.drawable.bg_pill_need)
        pill.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.pill_ok_text else R.color.pill_need_text)
        )
        button.visibility = if (granted) View.GONE else View.VISIBLE
        button.text = buttonLabel
    }

    /** Reads the system's enabled accessibility services — always up to date. */
    private fun isAccessibilityServiceEnabled(): Boolean {
        val manager = getSystemService(AccessibilityManager::class.java) ?: return false
        val expected = ComponentName(this, TranslatorAccessibilityService::class.java)
        val enabled = manager.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return enabled.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo
            if (serviceInfo != null) {
                ComponentName(serviceInfo.packageName, serviceInfo.name) == expected
            } else {
                info.id.startsWith("$packageName/")
            }
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }

    private fun openAccessibilitySettings() {
        val component = ComponentName(this, TranslatorAccessibilityService::class.java)
        // Opens this app's own accessibility detail page where available.
        val detail = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
        val list = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        runCatching { startActivity(detail) }.onFailure {
            runCatching { startActivity(list) }
                .onFailure { showSnackbar(getString(R.string.accessibility_open_settings)) }
        }
    }

    // ------------------------------------------------------------------ model state

    private fun refreshModelStatus() {
        modelCheckJob?.cancel()
        val tag = selectedLanguageTag
        binding.tvModelStatus.setText(R.string.model_checking)
        binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        binding.progressModel.visibility = View.GONE
        binding.btnDownloadModel.isEnabled = false

        modelCheckJob = lifecycleScope.launch {
            try {
                val ready = translationEngine.isModelDownloaded(tag, TranslateLanguage.KOREAN)
                binding.tvModelStatus.setText(if (ready) R.string.model_ready else R.string.model_missing)
                binding.tvModelStatus.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (ready) R.color.success else R.color.warning
                    )
                )
                binding.btnDownloadModel.isEnabled = !ready
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // ML Kit 초기화·모델 조회 실패가 앱 종료로 이어지지 않게 합니다.
                android.util.Log.e("FloatingTranslator", "모델 상태 확인 실패", t)
                binding.tvModelStatus.setText(R.string.model_missing)
                binding.btnDownloadModel.isEnabled = true
            }
        }
    }

    private fun downloadModel() {
        val tag = selectedLanguageTag
        binding.btnDownloadModel.isEnabled = false
        binding.progressModel.visibility = View.VISIBLE
        binding.tvModelStatus.setText(R.string.model_downloading)
        binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

        lifecycleScope.launch {
            try {
                val result = translationEngine.downloadModel(tag, TranslateLanguage.KOREAN)
                binding.progressModel.visibility = View.GONE
                if (result.isSuccess) {
                    binding.tvModelStatus.setText(R.string.model_ready)
                    binding.tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.success))
                    showSnackbar(getString(R.string.model_downloaded))
                } else {
                    binding.tvModelStatus.setText(R.string.model_download_failed)
                    binding.tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.danger))
                    binding.btnDownloadModel.isEnabled = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                android.util.Log.e("FloatingTranslator", "모델 다운로드 실패", t)
                binding.progressModel.visibility = View.GONE
                binding.tvModelStatus.setText(R.string.model_download_failed)
                binding.btnDownloadModel.isEnabled = true
            }
        }
    }

    // ------------------------------------------------------------------ service control

    private fun onToggleServiceClicked() {
        val state = TranslatorStatus.state.value
        val service = TranslatorAccessibilityService.active()

        if (state.floatingVisible && service != null) {
            AppPrefs.setFloatingVisible(this, false)
            service.hideFloatingFromApp()
            showSnackbar(getString(R.string.service_hidden))
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            showSnackbar(
                getString(R.string.permission_needed_overlay),
                actionLabel = getString(R.string.overlay_open_settings)
            ) { openOverlaySettings() }
            return
        }
        if (!isAccessibilityServiceEnabled()) {
            showSnackbar(
                getString(R.string.accessibility_needed_hint),
                actionLabel = getString(R.string.accessibility_open_settings)
            ) { openAccessibilitySettings() }
            return
        }

        AppPrefs.setFloatingVisible(this, true)
        if (service != null) {
            service.showFloatingFromApp()
            showSnackbar(getString(R.string.service_started))
        } else {
            // Accessibility is on but the service has not connected yet.
            showSnackbar(getString(R.string.accessibility_waiting))
        }
    }

    private fun renderServiceState(state: TranslatorStatus.State) {
        val accessibilityOn = isAccessibilityServiceEnabled()
        val running = accessibilityOn && state.floatingVisible

        binding.btnToggleService.setText(if (running) R.string.stop_button else R.string.start_button)
        binding.tvServiceStatus.setText(
            when {
                !accessibilityOn -> R.string.service_stopped
                running && state.realtimeEnabled -> R.string.service_running_realtime
                running -> R.string.service_running_manual
                else -> R.string.service_stopped
            }
        )
        binding.tvServiceStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (running) R.color.brand_primary else R.color.text_secondary
            )
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun showSnackbar(
        message: String,
        actionLabel: String? = null,
        action: (() -> Unit)? = null
    ) {
        val snackbar = Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG)
        if (actionLabel != null && action != null) {
            snackbar.setAction(actionLabel) { action() }
        }
        snackbar.show()
    }
}
