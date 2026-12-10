// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.app.StatusBarManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import io.github.bbbomb0.a2hhook.data.A2hStateEvents
import kotlinx.coroutines.launch

/**
 * Primary activity for A2H 音乐触感 (`v3.0.0`) Companion App.
 * Preserves `.MainActivity` and `<activity-alias android:name=".WebUiActivity">` for seamless
 * in-place upgrade over v2.
 */
class MainActivity : ComponentActivity() {
    private lateinit var viewModel: A2hViewModel

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == A2hStateEvents.ACTION) {
                viewModel.repository.onExternalStateChanged()
            }
        }
    }

    private val exportDiagnosticsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                lifecycleScope.launch {
                    val result = viewModel.exportDiagnostics()
                    result.onSuccess { text ->
                        runCatching {
                            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) }
                                ?: error("无法写入所选导出位置")
                        }.onSuccess {
                            Toast.makeText(this@MainActivity, "诊断报告已导出", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "导出失败", Toast.LENGTH_LONG).show()
                        }
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, err.message ?: "生成诊断报告失败", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

    private val pickBackgroundVisualMediaLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) handlePickedBackgroundUri(uri)
        }

    private val pickBackgroundFallbackLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) handlePickedBackgroundUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel = ViewModelProvider(this)[A2hViewModel::class.java]
        setContent {
            A2hCompanionApp(
                viewModel = viewModel,
                onExportDiag = { exportDiagnosticsLauncher.launch("A2HHook-v3-diagnostics.txt") },
                onPickBackgroundImage = ::launchBackgroundImagePicker,
                onOpenLink = ::openExternalLink,
                onRequestAddTile = ::requestAddQuickSettingsTile,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(stateReceiver, IntentFilter(A2hStateEvents.ACTION), Context.RECEIVER_NOT_EXPORTED)
        viewModel.setForeground(true)
    }

    override fun onStop() {
        runCatching { unregisterReceiver(stateReceiver) }
        viewModel.setForeground(false)
        // Defensively release any LTPO display-mode vote when backgrounded
        runCatching {
            val lp = window.attributes
            if (lp.preferredDisplayModeId != 0 || lp.preferredRefreshRate != 0f) {
                lp.preferredDisplayModeId = 0
                lp.preferredRefreshRate = 0f
                window.attributes = lp
            }
        }
        super.onStop()
    }

    private fun launchBackgroundImagePicker() {
        val launched = if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
            runCatching {
                pickBackgroundVisualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }.isSuccess
        } else {
            false
        }
        if (!launched) {
            runCatching {
                pickBackgroundFallbackLauncher.launch("image/*")
            }.onFailure {
                Toast.makeText(this, "未找到可用的相册或图片选择器", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handlePickedBackgroundUri(uri: Uri) {
        // Trigger the 100% offline full-screen interactive viewport cropper immediately!
        viewModel.openCustomBgCropper(pendingUri = uri)
    }

    private fun requestAddQuickSettingsTile(serviceClassName: String, label: String, iconRes: Int) {
        runCatching {
            val sbm = getSystemService(StatusBarManager::class.java)
            if (sbm == null) {
                Toast.makeText(this, "当前系统不支持快捷磁贴引导，请在控制中心手动添加", Toast.LENGTH_SHORT).show()
                return
            }
            val component = ComponentName(this, serviceClassName)
            val icon = Icon.createWithResource(this, iconRes)
            sbm.requestAddTileService(component, label, icon, mainExecutor) { resultCode ->
                val msg = when (resultCode) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已将「$label」磁贴添加到控制中心"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "「$label」磁贴已在控制中心"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "已取消添加磁贴"
                    else -> "请在控制中心编辑页手动添加「$label」"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }.onFailure {
            Toast.makeText(this, "请在控制中心编辑页手动添加「$label」磁贴", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openExternalLink(url: String) {
        ExternalLinkLauncher.open(this, url)
    }
}
