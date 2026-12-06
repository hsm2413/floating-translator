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
        binding.btnOverlayPermission.setOnClickListener { openOverlaySettings() }
        binding.btnAccessibilitySettings.setOnClickListener { openAccessibilitySettings() }
        binding.btnDownloadModel.setOnClickListener { downloadModel() }
        binding.btnToggleService.setOnClickListener { onToggleServiceClicked() }

        observeServiceState()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionRows()
        refreshModelStatus()
        renderServiceState(TranslatorStatus.state.value)
    }

    override fun onDestroy() {
        modelCheckJob?.cancel()
        translationEngine.close()
        super.onDestroy()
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
            val option = Languages.options[position]
            AppPrefs.setSourceLanguage(this, option.translateTag)
            refreshModelStatus()
        }
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TranslatorStatus.state.collect { state -> renderServiceState(state) }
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
            val ready = translationEngine.isModelDownloaded(tag, TranslateLanguage.KOREAN)
            binding.tvModelStatus.setText(if (ready) R.string.model_ready else R.string.model_missing)
            binding.tvModelStatus.setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (ready) R.color.success else R.color.warning
                )
            )
            binding.btnDownloadModel.isEnabled = !ready
        }
    }

    private fun downloadModel() {
        val tag = selectedLanguageTag
        binding.btnDownloadModel.isEnabled = false
        binding.progressModel.visibility = View.VISIBLE
        binding.tvModelStatus.setText(R.string.model_downloading)
        binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

        lifecycleScope.launch {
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
