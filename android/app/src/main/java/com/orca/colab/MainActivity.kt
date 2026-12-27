package com.orca.colab

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.orca.colab.auth.AuthorizationHost
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.WatcherConfig
import com.orca.colab.watcher.Notifications

class MainActivity : ComponentActivity(), AuthorizationHost {
    private var authorizationCallback: ((Intent?) -> Unit)? = null
    private val viewModel: MainViewModel by viewModels()
    private val authorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val callback = authorizationCallback
        authorizationCallback = null
        callback?.invoke(result.data)
    }
    private var filePickerCallback: ((Uri?) -> Unit)? = null
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val callback = filePickerCallback
        filePickerCallback = null
        callback?.invoke(uri)
    }

    override fun launchAuthorization(pendingIntent: PendingIntent, onResult: (Intent?) -> Unit) {
        authorizationCallback = onResult
        try {
            authorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } catch (_: Exception) {
            authorizationCallback = null
            onResult(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifications.ensureChannels(this)
        setContent {
            OceanHost(vm = viewModel, activity = this)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }
}

@Composable
private fun OceanHost(
    vm: MainViewModel,
    activity: MainActivity,
) {
    val ui by vm.ui.collectAsState()
    val watcher by vm.watcherState.collectAsState()
    val context = LocalContext.current

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importClientFromUri(context, uri)
    }

    val actions = OceanActions(
        onLogin = { vm.login(context) },
        onLogout = { vm.logout() },
        onRefreshSummary = { vm.refreshSummary() },
        onSaveConfig = { config: WatcherConfig -> vm.saveConfig(config) },
        onStartWatch = { ackUnconfirmed: Boolean -> vm.startWatch(ackUnconfirmed, context) },
        onStopWatch = { vm.stopWatch(context) },
        onReleaseRuntime = { rt: RuntimeInfo -> vm.releaseRuntime(rt) },
        onAckUnconfirmed = { vm.ackUnconfirmed() },
        onStopAlarm = { vm.stopAlarm() },
        onTestNtfy = { vm.testNtfy() },
        onClearBanner = { vm.clearBanner() },
        onImportClientJson = { raw: String -> vm.importClientJson(raw) },
        onImportClientFile = { filePicker.launch(arrayOf("application/json", "text/plain", "*/*")) },
        onRequestNotificationPermission = {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onOpenNotificationSettings = {
            val intent = if (Build.VERSION.SDK_INT >= 26) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
            }
            runCatching { context.startActivity(intent) }
        },
        onOpenSoundSettings = {
            runCatching { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }
        },
        onRequestIgnoreBatteryOptimization = {
            if (Build.VERSION.SDK_INT >= 26) {
                val pm = context.getSystemService(PowerManager::class.java)
                if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${context.packageName}")
                        })
                    }
                }
            }
        },
        onOpenUrl = { url ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        },
    )

    OceanApp(
        ui = ui,
        watcher = watcher,
        actions = actions,
    )
}
