package com.starcut.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.diagnostics.DiagConsentState
import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.diagnostics.StoredStarDiagnostic
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun DiagnosticsConsentDialog(
    onEnableAuto: () -> Unit,
    onLocalOnly: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onLocalOnly,
        containerColor = StarCutPalette.Surface,
        icon = { Icon(Icons.Rounded.BugReport, contentDescription = null, tint = StarCutPalette.StarBlue) },
        title = { Text("开启异常自动上报？", color = StarCutPalette.TextPrimary, fontSize = 17.sp) },
        text = {
            Text(
                text = "遇到闪退、内存强杀或合成失败时，自动上报脱敏错误栈与运行阶段以快速定位修复。\n\n绝不上传照片、文件名、路径或任何个人相册信息；你随时可在右上角「诊断」中切换或手动上传。",
                color = StarCutPalette.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        },
        confirmButton = {
            Button(
                onClick = onEnableAuto,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StarCutPalette.StarBlue,
                    contentColor = StarCutPalette.StarBlueDark
                )
            ) {
                Text("同意自动上报", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onLocalOnly) {
                Text("仅本地记录", color = StarCutPalette.TextSecondary)
            }
        }
    )
}

@Composable
internal fun DiagnosticsSheetContent(
    onToast: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var consent by remember { mutableStateOf(StarCutDiagnostics.getConsent(context)) }
    var telemetryEnabled by remember { mutableStateOf(OxTelemetry.isEnabled(context)) }
    var records by remember { mutableStateOf(StarCutDiagnostics.listStored(context)) }
    var uploading by remember { mutableStateOf(false) }

    val remoteDiagConfigured = StarCutDiagnostics.isRemoteUploadConfigured
    val telemetryConfigured = OxTelemetry.isEndpointConfigured()
    val pending = records.count { !it.uploaded }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.75f)
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("错误诊断与上报", color = StarCutPalette.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("仅记录脱敏报错堆栈与操作轨迹，不含任何图片与文件名", color = StarCutPalette.TextMuted, fontSize = 11.sp)
            }
            if (records.isNotEmpty()) {
                IconButton(onClick = {
                    StarCutDiagnostics.clearStored(context)
                    records = emptyList()
                    onToast("已清空本地诊断日志")
                }) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "清空", tint = StarCutPalette.TextMuted)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (remoteDiagConfigured) {
            // Auto-upload toggle card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StarCutPalette.Surface,
                border = BorderStroke(1.dp, StarCutPalette.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动上报闪退与合成失败", color = StarCutPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (consent == DiagConsentState.AUTO_UPLOAD) "已开启：出错时自动上报便于排查"
                            else "仅本地保存：可随时手动点下方按钮上传",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = consent == DiagConsentState.AUTO_UPLOAD,
                        onCheckedChange = { on ->
                            val next = if (on) DiagConsentState.AUTO_UPLOAD else DiagConsentState.LOCAL_ONLY
                            StarCutDiagnostics.setConsent(context, next)
                            consent = next
                            if (on) {
                                scope.launch {
                                    uploading = true
                                    StarCutDiagnostics.flushPending(context)
                                    records = StarCutDiagnostics.listStored(context)
                                    uploading = false
                                }
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
        }

        if (telemetryConfigured) {
            // Anonymous performance & UX telemetry opt-out card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StarCutPalette.Surface,
                border = BorderStroke(1.dp, StarCutPalette.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("匿名性能与体验统计", color = StarCutPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (telemetryEnabled) "已开启：匿名统计耗时、帧率与功能使用，绝不含照片/文件名/路径"
                            else "已关闭：已清空本地统计队列并停止一切匿名统计上报",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = telemetryEnabled,
                        onCheckedChange = { on ->
                            OxTelemetry.setEnabled(context, on)
                            telemetryEnabled = on
                            onToast(if (on) "已开启匿名性能与体验统计" else "已关闭匿名统计并清除本地队列")
                        }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
        }

        if (remoteDiagConfigured && pending > 0) {
            Button(
                onClick = {
                    scope.launch {
                        uploading = true
                        val (ok, fail) = StarCutDiagnostics.flushPending(context)
                        records = StarCutDiagnostics.listStored(context)
                        uploading = false
                        onToast(if (fail == 0) "已成功上报 $ok 条错误记录" else "已上报 $ok 条，$fail 条失败（请检查网络）")
                    }
                },
                enabled = !uploading,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StarCutPalette.StarBlue,
                    contentColor = StarCutPalette.StarBlueDark
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (uploading) {
                    CircularProgressIndicator(color = StarCutPalette.StarBlueDark, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("立即上报待传记录 ($pending)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("暂无异常或崩溃记录", color = StarCutPalette.TextMuted, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(records, key = { it.event.eventId }) { item ->
                    DiagnosticRowCard(
                        item = item,
                        timeText = fmt.format(Date(item.createdAtMs)),
                        onCopy = {
                            val jsonText = StarCutDiagnostics.json.encodeToString(item.event)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("StarCut Diagnostic", jsonText))
                            onToast("已复制脱敏错误 JSON")
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRowCard(
    item: StoredStarDiagnostic,
    timeText: String,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StarCutPalette.Surface,
        border = BorderStroke(1.dp, StarCutPalette.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = item.summary,
                    color = StarCutPalette.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.uploaded) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = "已上报", tint = StarCutPalette.Success, modifier = Modifier.size(14.dp))
                        Text("已上报", color = StarCutPalette.Success, fontSize = 10.sp)
                    } else {
                        Text("待上报", color = StarCutPalette.CometGold, fontSize = 10.sp)
                    }
                    IconButton(onClick = onCopy, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "复制 JSON", tint = StarCutPalette.TextSecondary, modifier = Modifier.size(15.dp))
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "$timeText · ${item.event.stage} / ${item.event.errorCode} · v${item.event.appVersion}",
                color = StarCutPalette.TextMuted,
                fontSize = 11.sp
            )
            item.event.stack.firstOrNull()?.let { top ->
                Spacer(Modifier.height(3.dp))
                Text(
                    text = top,
                    color = StarCutPalette.TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
        }
    }
}
