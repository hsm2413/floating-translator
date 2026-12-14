package com.hsm.floatingtranslator

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.ArrayAdapter
import android.widget.Filter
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
import com.hsm.floatingtranslator.translation.TranslationTimeoutException
import com.hsm.floatingtranslator.translation.describeTranslationFailure
import com.hsm.floatingtranslator.util.AppPrefs
import com.hsm.floatingtranslator.util.TranslatorStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Setup screen: the two permissions (overlay + accessibility), source language, an optional offline
 * (on-device) model download, and showing / hiding the floating control. No screen-sharing consent
 * is involved anymore.
 *
 * v3.1.0: 번역은 모델을 기다리지 않습니다. 모델이 없으면 인터넷으로 바로 번역되므로, 이 화면의
 * 모델 줄은 "지금 바로 쓸 수 있는지"를 알려 주고 다운로드는 **선택**으로 남깁니다.
 */
class MainActivity : AppCompatActivity() {

    private companion object {
        /**
         * 모델 다운로드 상한(v3.0.3). 넘기면 무한 대기 대신 실패로 끝내고 원인을 보여 줍니다.
         * (ML Kit 안쪽에도 같은 상한이 있지만, 화면이 "다운로드 중"에서 멈추지 않도록 여기서도 건다)
         */
        const val MODEL_DOWNLOAD_TIMEOUT_MS = 25_000L
    }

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
     * 지난번에 앱이 꺼졌다면 원인 한 줄을 보여 줍니다. 사용자가 이 화면을 캡처해 보내면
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

    /** 화면 조작 하나가 예외로 앱을 깨뜨리지 않게 감싸는 도구. */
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
        // v3.0.3: 기본 ArrayAdapter 를 쓰면 AutoCompleteTextView 가 지금 글자("영어")로 목록을
        // 걸러 선택지 하나만 보였습니다. 필터하지 않는 어댑터로 전체 언어를 항상 보여 줍니다.
        val adapter = NoFilterArrayAdapter(this, R.layout.item_dropdown, labels)
        binding.languageDropdown.setAdapter(adapter)
        binding.languageDropdown.threshold = 0
        binding.languageDropdown.setOnClickListener {
            guard("언어 목록 열기") { binding.languageDropdown.showDropDown() }
        }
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
                renderModelState(ready)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // ML Kit 초기화·모델 조회 실패가 앱 종료로 이어지지 않게 합니다.
                // (조회가 실패해도 온라인 번역으로 바로 쓸 수 있습니다.)
                android.util.Log.e("FloatingTranslator", "모델 상태 확인 실패", t)
                renderModelState(offlineReady = false)
            }
        }
    }

    /**
     * 모델 상태 줄을 그립니다(v3.1.0).
     * - 받아 둔 모델이 있으면: "기기 안 모델 준비됨 · 인터넷 없이도 번역"
     * - 없으면: "인터넷 연결로 바로 번역돼요 · 모델 없이 사용 가능" (경고가 아니라 안내입니다)
     *
     * 다운로드 버튼은 **선택 사항**이라 모델이 이미 있으면 숨깁니다.
     */
    private fun renderModelState(offlineReady: Boolean) {
        binding.tvModelStatus.setText(
            if (offlineReady) R.string.model_ready else R.string.model_online_ready
        )
        binding.tvModelStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (offlineReady) R.color.success else R.color.text_secondary
            )
        )
        binding.progressModel.visibility = View.GONE
        binding.btnDownloadModel.visibility = if (offlineReady) View.GONE else View.VISIBLE
        binding.btnDownloadModel.isEnabled = !offlineReady
    }

    private fun downloadModel() {
        val tag = selectedLanguageTag
        binding.btnDownloadModel.isEnabled = false
        binding.progressModel.visibility = View.VISIBLE
        binding.tvModelStatus.setText(R.string.model_downloading)
        binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

        lifecycleScope.launch {
            try {
                val result = withTimeoutOrNull(MODEL_DOWNLOAD_TIMEOUT_MS) {
                    translationEngine.downloadModel(tag, TranslateLanguage.KOREAN)
                }
                binding.progressModel.visibility = View.GONE
                if (result == null) {
                    // 25초 안에 응답이 없으면 이유를 남기고 끝냅니다(스피너가 계속 돌지 않게).
                    showModelFailure(
                        TranslationTimeoutException(
                            "모델 다운로드가 ${MODEL_DOWNLOAD_TIMEOUT_MS / 1000}초 안에 끝나지 않았습니다"
                        )
                    )
                    return@launch
                }
                result.fold(
                    onSuccess = {
                        renderModelState(offlineReady = true)
                        showSnackbar(getString(R.string.model_downloaded))
                    },
                    onFailure = { error -> showModelFailure(error) }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                showModelFailure(t)
            }
        }
    }

    /**
     * 다운로드 실패를 **원인과 함께** 보여 줍니다(v3.0.3). "받지 못했어요"만 뜨면 Google Play
     * 서비스 문제인지 네트워크(VPN·DNS) 문제인지 알 수 없었습니다. 상태 줄에는 짧은 원인,
     * 스낵바에는 같은 원인과 확인할 곳을 보여 주고, 전체 내용은 logcat 에 남깁니다.
     */
    private fun showModelFailure(error: Throwable?) {
        val reason = describeTranslationFailure(error)
        android.util.Log.e("FloatingTranslator", "모델 다운로드 실패: $reason", error)
        binding.progressModel.visibility = View.GONE
        binding.tvModelStatus.setText(getString(R.string.model_download_failed_reason, reason))
        binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
        binding.btnDownloadModel.visibility = View.VISIBLE
        binding.btnDownloadModel.isEnabled = true
        showSnackbar("$reason\n${getString(R.string.model_download_failed_hint)}")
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

/**
 * 언어 목록이 현재 선택값으로 걸러지지 않게 하는 어댑터 (v3.0.3).
 *
 * `MaterialAutoCompleteTextView` 는 화면에 적혀 있는 글자("영어")로 목록을 필터링합니다.
 * 기본 `ArrayAdapter` 를 그대로 쓰면 14개 선택지 중 "영어" 하나만 남아, 사용자에게는
 * "원본 언어가 왜 영어밖에 없나"로 보였습니다. 필터가 항상 전체 목록을 돌려주게 해서
 * 언제나 14개가 모두 보이게 합니다.
 */
private class NoFilterArrayAdapter(
    context: Context,
    resource: Int,
    private val allLabels: List<String>
) : ArrayAdapter<String>(context, resource, allLabels) {

    private val allItemsFilter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults =
            FilterResults().apply {
                // 입력한 글자와 상관없이 전체 목록.
                values = allLabels
                count = allLabels.size
            }

        @Suppress("UNCHECKED_CAST")
        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            // 목록 자체는 바꾸지 않고(14개 그대로) 화면만 다시 그립니다.
            notifyDataSetChanged()
        }
    }

    override fun getFilter(): Filter = allItemsFilter
}

