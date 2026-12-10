// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import io.github.bbbomb0.a2hhook.data.A2hStateEvents
import kotlinx.coroutines.launch

/**
 * Primary activity for A2HHook Lite v2.0 Companion App.
 * Legacy launcher & HyperOS QS links resolve via `<activity-alias android:name=".WebUiActivity">`.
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel = ViewModelProvider(this)[A2hViewModel::class.java]
        setContent {
            A2hCompanionApp(
                viewModel = viewModel,
                onExportDiag = { exportDiagnosticsLauncher.launch("A2HHook-v2-diagnostics.txt") },
                onOpenLink = ::openExternalLink,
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
        super.onStop()
    }

    private fun openExternalLink(url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        if (uri.scheme !in setOf("https", "mqqapi")) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri)
            if (uri.scheme == "mqqapi") {
                intent.setPackage("com.tencent.mobileqq")
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, "未找到可打开此链接的应用", Toast.LENGTH_SHORT).show()
        }
    }
}
