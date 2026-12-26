package com.nanovoice.app

import android.Manifest
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.nanovoice.app.ime.tiles.BankingModeTileService
import com.nanovoice.app.ime.tiles.QuickSettingsTileStateResolver
import com.nanovoice.app.ime.tiles.SwitchKeyboardTileService
import com.nanovoice.app.keyboard.clipboard.ScreenshotClipboardObserver
import com.nanovoice.app.keyboard.clipboard.SmsOtpObserver
import com.nanovoice.app.ui.MainScreen
import com.nanovoice.app.ui.MainViewModel
import com.nanovoice.app.ui.theme.NanoVoiceTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var pendingInstallApk: File? = null
    private val pendingOpenSheet = mutableStateOf<String?>(null)

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshSystemStatus()
    }

    private val photosPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshSystemStatus()
    }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemStatus()
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Proceed with foreground service download regardless of notification grant
        viewModel.startModelDownload()
    }

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = pendingInstallApk
        if (pending != null && pending.isFile && viewModel.canRequestPackageInstalls()) {
            pendingInstallApk = null
            launchApkInstaller(pending)
        }
    }

    override fun onStop() {
        viewModel.cancelTestRecording()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        handleIncomingIntent(intent)

        setContent {
            NanoVoiceTheme {
                MainScreen(
                    viewModel = viewModel,
                    pendingOpenSheet = pendingOpenSheet.value,
                    onConsumeOpenSheet = { pendingOpenSheet.value = null },
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onRequestPhotosPermission = {
                        photosPermissionLauncher.launch(ScreenshotClipboardObserver.requiredPhotosPermission())
                    },
                    onRequestSmsPermission = {
                        smsPermissionLauncher.launch(SmsOtpObserver.requiredSmsPermissions())
                    },
                    onOpenAppInfoSettings = { openAppInfoSettings() },
                    onRequestDownloadWithNotifCheck = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            viewModel.startModelDownload()
                        }
                    },
                    onOpenImeSettings = { openImeSettings() },
                    onShowImePicker = { showImePicker() },
                    onAddSwitchKeyboardTile = {
                        requestAddQuickSettingsTile(
                            serviceClass = SwitchKeyboardTileService::class.java,
                            labelResId = R.string.qs_tile_switch_keyboard_label,
                            iconResId = R.drawable.ic_qs_keyboard_switch
                        )
                    },
                    onAddBankingModeTile = {
                        requestAddQuickSettingsTile(
                            serviceClass = BankingModeTileService::class.java,
                            labelResId = R.string.qs_tile_banking_mode_label,
                            iconResId = R.drawable.ic_qs_banking_mode
                        )
                    },
                    onOpenVoiceInputSettings = { openVoiceInputSettings() },
                    onOpenNotificationListenerSettings = { openNotificationListenerSettings() },
                    onInstallApk = { apkFile -> requestInstallOrLaunch(apkFile) },
                    onShareTrainingZip = { zipFile -> shareTrainingZip(zipFile) },
                    onShowMessage = { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val sheet = intent?.getStringExtra(EXTRA_OPEN_SHEET)
        if (!sheet.isNullOrBlank()) {
            pendingOpenSheet.value = sheet
            intent.removeExtra(EXTRA_OPEN_SHEET)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
    }

    private fun requestInstallOrLaunch(apkFile: File) {
        if (!apkFile.isFile) {
            Toast.makeText(this, "Update APK file missing — please re-download.", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !viewModel.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            Toast.makeText(this, "Allow NanoVoice to install updates, then return.", Toast.LENGTH_LONG).show()
            try {
                installPermissionLauncher.launch(viewModel.buildUnknownSourcesSettingsIntent())
            } catch (_: Exception) {
                Toast.makeText(this, "Enable 'Install unknown apps' for NanoVoice in Settings.", Toast.LENGTH_LONG).show()
            }
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            startActivity(viewModel.buildInstallIntent(apkFile))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not launch installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareTrainingZip(zipFile: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", zipFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "NanoVoice Training Data Export")
                clipData = ClipData.newUri(contentResolver, zipFile.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Export Training Data (.zip)"))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not share export: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openImeSettings() {
        startActivitySafely(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
    }

    private fun openNotificationListenerSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            if (startActivitySafely(intent)) return
        }
    }

    private fun openAppInfoSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivitySafely(intent)
    }

    private fun showImePicker() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showInputMethodPicker()
    }

    private fun requestAddQuickSettingsTile(
        serviceClass: Class<*>,
        labelResId: Int,
        iconResId: Int
    ) {
        val label = getString(labelResId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val statusBarManager = getSystemService(StatusBarManager::class.java)
            if (statusBarManager == null) {
                Toast.makeText(
                    this,
                    "Swipe down Quick Settings, tap Edit, and add \"$label\".",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            runCatching {
                statusBarManager.requestAddTileService(
                    ComponentName(this, serviceClass),
                    label,
                    Icon.createWithResource(this, iconResId),
                    mainExecutor
                ) { resultCode ->
                    val message = QuickSettingsTileStateResolver.formatAddTileResultMessage(label, resultCode)
                    if (message != null) {
                        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure {
                Toast.makeText(
                    this,
                    "Swipe down Quick Settings, tap Edit, and add \"$label\".",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            Toast.makeText(
                this,
                "Swipe down Quick Settings, tap Edit, and drag \"$label\" into your tiles.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openVoiceInputSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent("android.settings.VOICE_INPUT_SETTINGS"),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            if (startActivitySafely(intent)) return
        }
    }

    private fun startActivitySafely(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val EXTRA_OPEN_SHEET = "open_sheet"
        const val SHEET_SNIPPETS = "snippets"
        const val SHEET_VOCAB = "vocab"
    }
}
