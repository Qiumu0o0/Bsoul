package com.smartledger.ui.backup

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartledger.ui.components.SmartLedgerDialog
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CsvExporter
import com.smartledger.util.CsvImporter
import com.smartledger.util.BillCsvFormat
import com.smartledger.util.BillCsvPreview
import com.smartledger.util.BillFileImporter
import com.smartledger.ui.components.CurrencyPicker
import com.smartledger.ui.theme.LocalLedgerCurrency
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

data class BackupInfo(
    val fileName: String,
    val date: String,
    val size: String,
    val recordCount: Int,
    val entry: com.smartledger.util.BackupStorage.Entry
)

class BackupViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application

    private val _backupHistory = MutableStateFlow<List<BackupInfo>>(emptyList())
    val backupHistory: StateFlow<List<BackupInfo>> = _backupHistory

    private val _isBackingUp = MutableStateFlow(false)
    val isBackingUp: StateFlow<Boolean> = _isBackingUp

    private val _isRestoring = MutableStateFlow(false)
    val isRestoring: StateFlow<Boolean> = _isRestoring

    private val _restoreResult = MutableStateFlow<CsvImporter.ImportReport?>(null)
    val restoreResult: StateFlow<CsvImporter.ImportReport?> = _restoreResult

    private val _preview = MutableStateFlow<BillCsvPreview?>(null)
    val preview: StateFlow<BillCsvPreview?> = _preview

    init {
        loadBackupHistory()
    }

    fun loadBackupHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            val entries = com.smartledger.util.BackupStorage.listBackups(context)
            _backupHistory.value = entries.map { e ->
                BackupInfo(
                    fileName = e.fileName,
                    date = com.smartledger.util.BackupStorage.formatDate(e.dateMs),
                    size = com.smartledger.util.BackupStorage.formatSize(e.sizeBytes),
                    recordCount = com.smartledger.util.BackupStorage.countCsvRecords(context, e),
                    entry = e
                )
            }
        }
    }

    fun backup(context: Context) {
        viewModelScope.launch {
            _isBackingUp.value = true
            val uri = CsvExporter.export(context)
            _isBackingUp.value = false
            if (uri != null) {
                Toast.makeText(
                    context,
                    "备份成功，已保存到「下载/SmartLedger」（卸载后仍可恢复）",
                    Toast.LENGTH_LONG
                ).show()
                loadBackupHistory()
            } else {
                Toast.makeText(context, "备份失败：无数据或无法写入存储", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val _selectedFile = MutableStateFlow<android.net.Uri?>(null)
    val selectedFile: StateFlow<android.net.Uri?> = _selectedFile

    fun previewBill(context: Context, uri: android.net.Uri, currency: String, year: String, password: String) {
        if (_isRestoring.value || _isBackingUp.value) return
        _selectedFile.value = uri
        _preview.value = null
        _restoreResult.value = null
        _isRestoring.value = true
        viewModelScope.launch {
            try {
                BillFileImporter.previewFromUri(context, uri, currency, year, password)
                    .onSuccess { data ->
                        if (data.entries.isEmpty()) _restoreResult.value = CsvImporter.emptyPreviewReport(data)
                        else _preview.value = data
                    }
                    .onFailure { _restoreResult.value = CsvImporter.ImportReport(error = it.message ?: "无法读取账单文件") }
            } finally { _isRestoring.value = false }
        }
    }

    fun dismissPreview() { _preview.value = null }

    fun importPrepared(context: Context, data: BillCsvPreview) {
        if (_isRestoring.value) return
        _preview.value = null
        viewModelScope.launch {
            _isRestoring.value = true
            try {
                _restoreResult.value = CsvImporter.importPreview(context, data)
                _selectedFile.value = null
                loadBackupHistory()
            } finally { _isRestoring.value = false }
        }
    }

    fun clearRestoreResult() {
        _restoreResult.value = null
    }

    fun deleteBackup(info: BackupInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (info.entry.contentUri != null) {
                    context.contentResolver.delete(info.entry.contentUri, null, null)
                }
                info.entry.file?.delete()
                // 清理各目录同名文件
                com.smartledger.util.BackupStorage.appFileDirs(context).forEach { dir ->
                    File(dir, info.fileName).delete()
                }
            } catch (_: Exception) {
            }
            loadBackupHistory()
        }
    }
}

@Composable
fun BackupScreen(
    onBack: () -> Unit = {},
    viewModel: BackupViewModel = viewModel()
) {
    val context = LocalContext.current
    val backupHistory by viewModel.backupHistory.collectAsState()
    val isBackingUp by viewModel.isBackingUp.collectAsState()
    val isRestoring by viewModel.isRestoring.collectAsState()
    val restoreResult by viewModel.restoreResult.collectAsState()
    val preview by viewModel.preview.collectAsState()
    val selectedCurrency = LocalLedgerCurrency.current
    var importCurrency by remember(selectedCurrency) { mutableStateOf(selectedCurrency) }
    val selectedFile by viewModel.selectedFile.collectAsState()
    var showImportOptions by remember { mutableStateOf(false) }
    var pdfYear by remember { mutableStateOf("") }
    var pdfPassword by remember { mutableStateOf("") }

    val lastBackup = backupHistory.firstOrNull()

    // 删除确认弹窗
    var showDeleteConfirm by remember { mutableStateOf<BackupInfo?>(null) }

    val openDocumentLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            viewModel.previewBill(context, uri, importCurrency.name, pdfYear, pdfPassword)
            pdfPassword = ""
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(SmartLedgerColors.bg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 80.dp)
        ) {
            // ═══ 顶部栏 ═══
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "返回", tint = SmartLedgerColors.fg)
                    }
                    Text(
                        text = "账单导入与备份",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = SmartLedgerColors.fg
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }

            // ═══ 备份状态卡片 ═══
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        StatusRow("备份状态", "正常", SmartLedgerColors.income)
                        StatusRow("上次备份", lastBackup?.date ?: "暂无", SmartLedgerColors.fg)
                        StatusRow("文件大小", lastBackup?.size ?: "-", SmartLedgerColors.fg)
                        StatusRow("记录总数", "${lastBackup?.recordCount ?: 0} 笔", SmartLedgerColors.fg)
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }

            item {
                Button(
                    onClick = { viewModel.backup(context) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(48.dp),
                    enabled = !isBackingUp && !isRestoring
                ) { Text(if (isBackingUp) "备份中…" else "立即备份") }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("导入账单", style = MaterialTheme.typography.titleMedium)
                        Text("选择文件后自动识别 CSV 或 PDF，以及微信、支付宝、银行和 Bsoul 备份格式。预览确认后入账，并按币种计入统计。",
                            style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                        Text("文件未注明币种时使用", style = MaterialTheme.typography.bodySmall)
                        CurrencyPicker(importCurrency, { importCurrency = it }, enabled = !isRestoring)
                        Text("微信、支付宝和旧版 Bsoul 备份默认人民币；银行账单请核对币种。",
                            style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                        TextButton(onClick = { showImportOptions = !showImportOptions }, enabled = !isRestoring) {
                            Text(if (showImportOptions) "收起更多选项" else "更多选项（PDF 密码、年份）")
                        }
                        if (showImportOptions) {
                            OutlinedTextField(
                                value = pdfYear, onValueChange = { pdfYear = it.take(4) },
                                label = { Text("PDF 省略年份时使用的年份（可选）") },
                                supportingText = { Text("如日期为 28 Dec，请填 2026；仅适用于不跨年的 PDF。CSV 会忽略此设置。") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true, enabled = !isRestoring, modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = pdfPassword, onValueChange = { pdfPassword = it },
                                label = { Text("PDF 文件密码（可选）") },
                                supportingText = { Text("仅用于打开本次文件，不保存密码。") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true, enabled = !isRestoring, modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Button(enabled = !isRestoring && !isBackingUp, onClick = {
                            openDocumentLauncher.launch(arrayOf("*/*"))
                        }) { Text(if (isRestoring) "自动识别中…" else "选择账单文件") }
                        if (selectedFile != null) {
                            TextButton(enabled = !isRestoring && !isBackingUp, onClick = {
                                selectedFile?.let { viewModel.previewBill(context, it, importCurrency.name, pdfYear, pdfPassword) }
                                pdfPassword = ""
                            }) { Text("按当前选项重新识别上次文件") }
                        }
                        Text("支持文字版 PDF；扫描件、Excel 和压缩包暂不支持。",
                            style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                    }
                }
            }

            item {
                Text(
                    text = "备份保存在手机「下载/SmartLedger」目录；历史备份也会通过同一流程识别、预览后恢复。",
                    style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }

            // ═══ 备份历史标题 ═══
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "备份历史",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = SmartLedgerColors.fg
                    )
                    IconButton(onClick = { viewModel.loadBackupHistory() }) {
                        Icon(Icons.Outlined.Info, contentDescription = "刷新", tint = SmartLedgerColors.fgSecondary)
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }

            // ═══ 备份历史列表 ═══
            if (backupHistory.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "暂无备份记录",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SmartLedgerColors.fgSecondary
                        )
                    }
                }
            } else {
                items(backupHistory) { backup ->
                    BackupHistoryItem(
                        backup = backup,
                        onRestore = {
                            val uri = backup.entry.contentUri ?: backup.entry.file?.let { android.net.Uri.fromFile(it) }
                            if (uri != null) viewModel.previewBill(context, uri, importCurrency.name, pdfYear, pdfPassword)
                            pdfPassword = ""
                        },
                        enabled = !isRestoring && !isBackingUp,
                        onDelete = { showDeleteConfirm = backup }
                    )
                }
            }
        }
    }

    // ═══ 恢复结果弹窗 ═══
    preview?.let { data ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissPreview() },
            title = { Text("\u5bfc\u5165\u9884\u89c8 \u00b7 ${data.format}") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("\u53ef\u5bfc\u5165 ${data.entries.size} \u6761\uff0c\u8df3\u8fc7 ${data.skipped} \u6761\uff0c\u5f02\u5e38 ${data.invalid} \u6761")
                    data.entries.groupBy { it.currency to it.type }.forEach { (group, entries) ->
                        val direction = if (group.second == "expense") "\u652f\u51fa" else "\u6536\u5165"
                        Text("${group.first} $direction ${com.smartledger.util.CurrencyUtil.format(entries.sumOf { it.amount })}")
                    }
                    data.entries.take(3).forEach { entry ->
                        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(entry.time))
                        val direction = if (entry.type == "expense") "\u652f\u51fa" else "\u6536\u5165"
                        Text("$date \u00b7 $direction ${entry.currency} ${entry.amount}\n${entry.merchant.orEmpty().take(60)}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (data.format != BillCsvFormat.BSOUL.label) Text("\u94f6\u884c\u4e0e\u652f\u4ed8\u5e73\u53f0\u53ef\u80fd\u8bb0\u8f7d\u540c\u4e00\u7b14\u6536\u652f\uff0c\u8bf7\u907f\u514d\u91cd\u53e0\u5bfc\u5165\u3002", style = MaterialTheme.typography.bodySmall)
                    if (data.entries.any { it.dateOnly }) Text("\u90e8\u5206\u94f6\u884c\u8bb0\u5f55\u53ea\u6709\u65e5\u671f\uff0c\u4e0d\u4f1a\u4e0e\u5b9e\u65f6\u901a\u77e5\u81ea\u52a8\u5408\u5e76\u3002", style = MaterialTheme.typography.bodySmall)
                    data.issues.forEach { Text(it, color = SmartLedgerColors.expense, style = MaterialTheme.typography.bodySmall) }
                    data.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.importPrepared(context, data) }) { Text("\u786e\u8ba4\u5bfc\u5165") } },
            dismissButton = { TextButton(onClick = { viewModel.dismissPreview() }) { Text("\u53d6\u6d88") } }
        )
    }

    restoreResult?.let { report ->
        val success = report.error == null
        val resultText = listOfNotNull(
            report.error,
            report.format.takeIf { it.isNotBlank() },
            "新增 ${report.added} 条，重复 ${report.duplicates} 条，跳过 ${report.skipped} 条，异常 ${report.invalid} 条",
            report.currencies.takeIf { it.isNotEmpty() }?.let { "对应账本：${it.sorted().joinToString("、")}（可在顶部切换查看统计）" },
            report.issues.takeIf { it.isNotEmpty() }?.joinToString("\n")
        ).joinToString("\n")
        SmartLedgerDialog(
            onDismissRequest = { viewModel.clearRestoreResult() },
            icon = if (success) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            iconTint = if (success) SmartLedgerColors.income else SmartLedgerColors.expense,
            title = if (success) "\u5904\u7406\u5b8c\u6210" else "\u5bfc\u5165\u5931\u8d25",
            content = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(resultText) }
            },
            confirmText = "\u786e\u5b9a",
            dismissText = "",
            onConfirm = { viewModel.clearRestoreResult() }
        )
    }

    // ═══ 删除确认弹窗 ═══
    showDeleteConfirm?.let { backup ->
        SmartLedgerDialog(
            onDismissRequest = { showDeleteConfirm = null },
            iconTint = SmartLedgerColors.expense,
            title = "删除备份",
            text = "确定要删除「${backup.date}」的备份文件吗？\n\n删除后无法恢复。",
            confirmText = "删除",
            confirmColor = SmartLedgerColors.expense,
            onConfirm = {
                viewModel.deleteBackup(backup)
                showDeleteConfirm = null
            },
            dismissText = "取消"
        )
    }
}

@Composable
private fun StatusRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = SmartLedgerColors.fgSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = valueColor
        )
    }
}

@Composable
private fun BackupHistoryItem(
    backup: BackupInfo,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(SmartLedgerColors.income, RoundedCornerShape(4.dp))
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = backup.date,
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.fg
            )
            Text(
                text = "${backup.size} · ${backup.recordCount} 笔",
                style = MaterialTheme.typography.bodySmall,
                color = SmartLedgerColors.fgSecondary
            )
        }

        TextButton(onClick = onRestore, enabled = enabled) {
            Text(
                text = "恢复",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.accent
            )
        }
        TextButton(onClick = onDelete, enabled = enabled) {
            Text(
                text = "删除",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.expense
            )
        }
    }
}
