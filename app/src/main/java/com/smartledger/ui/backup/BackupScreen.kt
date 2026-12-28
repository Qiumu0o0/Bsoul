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
import com.smartledger.util.PdfBillImporter
import com.smartledger.util.LedgerCurrency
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

    fun restore(context: Context, info: BackupInfo) {
        viewModelScope.launch {
            _isRestoring.value = true
            try { _restoreResult.value = CsvImporter.restoreDetailed(context, info.entry) }
            finally { _isRestoring.value = false }
        }
    }

    fun previewFromUri(context: Context, uri: android.net.Uri, format: BillCsvFormat, currency: String) {
        viewModelScope.launch {
            _isRestoring.value = true
            try {
                CsvImporter.previewFromUri(context, uri, format, currency)
                    .onSuccess { data ->
                        if (data.entries.isEmpty()) _restoreResult.value = CsvImporter.ImportReport(
                            format = data.format, skipped = data.skipped, invalid = data.invalid, issues = data.issues
                        ) else _preview.value = data
                    }
                    .onFailure { _restoreResult.value = CsvImporter.ImportReport(error = it.message ?: "无法读取账单文件") }
            } finally { _isRestoring.value = false }
        }
    }

    fun dismissPreview() { _preview.value = null }

    fun previewPdf(context: Context, uri: android.net.Uri, currency: String, yearText: String, password: String) {
        if (_isRestoring.value) return
        val year = yearText.trim().takeIf { it.isNotEmpty() }
        if (year != null && (!year.matches(Regex("\\d{4}")) || year.toInt() !in 1900..2200)) {
            _restoreResult.value = CsvImporter.ImportReport(error = "年份应为 1900 至 2200 的四位数字")
            return
        }
        viewModelScope.launch {
            _isRestoring.value = true
            try {
                PdfBillImporter.previewFromUri(context, uri, currency, year?.toInt(), password)
                    .onSuccess { data ->
                        if (data.entries.isEmpty()) _restoreResult.value = CsvImporter.ImportReport(
                            format = data.format, skipped = data.skipped, invalid = data.invalid,
                            issues = (data.issues + data.warnings).take(5)
                        ) else _preview.value = data
                    }
                    .onFailure { _restoreResult.value = CsvImporter.ImportReport(error = it.message ?: "无法读取 PDF 账单") }
            } finally { _isRestoring.value = false }
        }
    }

    fun importPrepared(context: Context, data: BillCsvPreview) {
        if (_isRestoring.value) return
        _preview.value = null
        viewModelScope.launch {
            _isRestoring.value = true
            try {
                _restoreResult.value = CsvImporter.importPreview(context, data)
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
    var importFormat by remember { mutableStateOf(BillCsvFormat.AUTO) }
    var formatMenu by remember { mutableStateOf(false) }
    var pdfYear by remember { mutableStateOf("") }
    var pdfPassword by remember { mutableStateOf("") }

    val lastBackup = backupHistory.firstOrNull()

    // 恢复确认弹窗
    var showRestoreConfirm by remember { mutableStateOf<BackupInfo?>(null) }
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
            viewModel.previewFromUri(context, uri, importFormat, importCurrency.name)
        }
    }

    val openPdfLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.previewPdf(context, uri, importCurrency.name, pdfYear, pdfPassword)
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
                        text = "数据备份",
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

            // ═══ 操作按钮 ═══
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = { viewModel.backup(context) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SmartLedgerColors.accent),
                        enabled = !isBackingUp && !isRestoring
                    ) {
                        if (isBackingUp) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("立即备份")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val first = backupHistory.firstOrNull()
                            if (first != null) {
                                showRestoreConfirm = first
                            } else {
                                openDocumentLauncher.launch(arrayOf("text/*", "text/csv", "*/*"))
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        enabled = !isRestoring && !isBackingUp
                    ) {
                        if (isRestoring) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = SmartLedgerColors.accent,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(if (backupHistory.isEmpty()) "选择文件" else "恢复备份")
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("\u5bfc\u5165\u5e73\u53f0 CSV \u8d26\u5355", style = MaterialTheme.typography.titleMedium)
                        Box {
                            OutlinedButton(onClick = { formatMenu = true }, enabled = !isRestoring) {
                                Text(importFormat.label + " \u25be")
                            }
                            DropdownMenu(expanded = formatMenu, onDismissRequest = { formatMenu = false }) {
                                BillCsvFormat.entries.forEach { option ->
                                    DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                        importFormat = option
                                        if (option == BillCsvFormat.COMMBANK) importCurrency = LedgerCurrency.AUD
                                        formatMenu = false
                                    })
                                }
                            }
                        }
                        Text("\u94f6\u884c\u6587\u4ef6\u9ed8\u8ba4\u5e01\u79cd\uff08\u6709\u5e01\u79cd\u5217\u65f6\u4f18\u5148\u8bfb\u53d6\u6587\u4ef6\uff09", style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                        CurrencyPicker(importCurrency, { importCurrency = it }, enabled = !isRestoring)
                        Text("\u652f\u6301\u5fae\u4fe1\u3001\u652f\u4ed8\u5b9d\u3001Bsoul \u53ca\u517c\u5bb9\u5217\u683c\u5f0f\u7684\u94f6\u884c CSV\u3002\u94f6\u884c\u6709\u7b26\u53f7\u91d1\u989d\u6309\u8d1f\u6570\u652f\u51fa\u3001\u6b63\u6570\u6536\u5165\u5904\u7406\uff1b\u5bfc\u5165\u524d\u5148\u9884\u89c8\u3002",
                            style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                        Button(enabled = !isRestoring && !isBackingUp, onClick = {
                            openDocumentLauncher.launch(arrayOf("text/*", "text/csv", "application/csv", "*/*"))
                        }) { Text(if (isRestoring) "\u5904\u7406\u4e2d\u2026" else "\u9009\u62e9 CSV \u6587\u4ef6") }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("导入 PDF 银行账单", style = MaterialTheme.typography.titleMedium)
                        Text("支持可复制文字、含日期/摘要/金额或借贷列的表格。扫描件暂不支持。解析在本机完成，确认预览后才入账。",
                            style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
                        Text("默认币种（文件有币种列时优先读取文件）", style = MaterialTheme.typography.bodySmall)
                        CurrencyPicker(importCurrency, { importCurrency = it }, enabled = !isRestoring)
                        OutlinedTextField(
                            value = pdfYear, onValueChange = { pdfYear = it.take(4) },
                            label = { Text("省略年份时使用的年份（可选）") },
                            supportingText = { Text("如日期为 28 Dec，请填 2026；仅适用于不跨年的账单。") },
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
                        Button(enabled = !isRestoring && !isBackingUp, onClick = {
                            openPdfLauncher.launch(arrayOf("application/pdf"))
                        }) { Text(if (isRestoring) "处理中…" else "选择 PDF 文件") }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }

            item {
                Text(
                    text = "备份保存在手机「下载/SmartLedger」目录，卸载重装后仍可在此恢复；也可点「选择文件」导入 CSV。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SmartLedgerColors.fgSecondary,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }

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
                        onRestore = { showRestoreConfirm = backup },
                        onDelete = { showDeleteConfirm = backup }
                    )
                }
            }
        }
    }

    // ═══ 恢复确认弹窗 ═══
    showRestoreConfirm?.let { backup ->
        SmartLedgerDialog(
            onDismissRequest = { showRestoreConfirm = null },
            icon = Icons.Outlined.Info,
            iconTint = SmartLedgerColors.accent,
            title = "恢复备份",
            text = "将从「${backup.fileName}」恢复 ${backup.recordCount} 条记录。\n\n已有数据不会被覆盖，恢复的记录将追加到现有数据中。",
            confirmText = "开始恢复",
            onConfirm = {
                showRestoreConfirm = null
                viewModel.restore(context, backup)
            },
            dismissText = "取消"
        )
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
        SmartLedgerDialog(
            onDismissRequest = { viewModel.clearRestoreResult() },
            iconTint = if (success) SmartLedgerColors.income else SmartLedgerColors.expense,
            title = if (success) "\u5904\u7406\u5b8c\u6210" else "\u5bfc\u5165\u5931\u8d25",
            text = report.error ?: "${report.format}\n\u65b0\u589e ${report.added} \u6761\uff0c\u91cd\u590d ${report.duplicates} \u6761\uff0c\u8df3\u8fc7 ${report.skipped} \u6761\uff0c\u5f02\u5e38 ${report.invalid} \u6761" +
                if (report.issues.isEmpty()) "" else "\n" + report.issues.joinToString("\n"),
            confirmText = "\u786e\u5b9a",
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
    onDelete: () -> Unit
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

        TextButton(onClick = onRestore) {
            Text(
                text = "恢复",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.accent
            )
        }
        TextButton(onClick = onDelete) {
            Text(
                text = "删除",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.expense
            )
        }
    }
}
