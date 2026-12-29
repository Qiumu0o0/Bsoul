package com.smartledger.util

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.SmartCategorizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

object CsvImporter {
    data class ImportReport(
        val format: String = "", val added: Int = 0, val duplicates: Int = 0,
        val skipped: Int = 0, val invalid: Int = 0, val issues: List<String> = emptyList(),
        val error: String? = null, val currencies: Set<String> = emptySet()
    )

    fun emptyPreviewReport(data: BillCsvPreview): ImportReport = ImportReport(
        format = data.format, skipped = data.skipped, invalid = data.invalid,
        issues = (data.issues + data.warnings).take(5),
        error = if (data.invalid > 0) "未导入任何账单，请检查下方异常原因，修改选项后重新识别。" else null
    )

    private fun readText(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= BillCsvParser.MAX_BYTES) { "CSV 文件不能超过 20 MB，请分批导入" }
            bytes.write(buffer, 0, count)
        }
        return BillCsvParser.decode(bytes.toByteArray())
    }

    suspend fun previewFromUri(
        context: Context, uri: Uri, format: BillCsvFormat = BillCsvFormat.AUTO,
        currency: String = CurrencyManager.selected.value.name
    ): Result<BillCsvPreview> = withContext(Dispatchers.IO) {
        try {
            val input = requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开 CSV 文件" }
            Result.success(input.use { BillCsvParser.parse(readText(it), format, currency) })
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun importPreview(context: Context, preview: BillCsvPreview): ImportReport = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getInstance(context)
            db.withTransaction {
                val dao = db.transactionDao()
                val categories = db.categoryDao().getAllOnce()
                val usedExistingIds = mutableSetOf<Long>()
                var added = 0
                var duplicates = 0
                var invalid = preview.invalid
                val issues = preview.issues.toMutableList()
                for (entry in preview.entries) {
                    val keyed = (listOf(entry.key) + entry.alternateKeys).firstNotNullOfOrNull { dao.getByNotificationKey(it) }
                    if (keyed != null) {
                        if (keyed.currency == entry.currency && keyed.type == entry.type &&
                            CurrencyUtil.toCents(keyed.amount) == CurrencyUtil.toCents(entry.amount)) duplicates++
                        else {
                            invalid++
                            if (issues.size < 5) issues += "第 ${entry.record} 条记录：交易标识与已有金额或币种冲突，请人工核对"
                        }
                        continue
                    }
                    // Date-only bank exports cannot reliably match time-stamped notifications.
                    // CSV rows have their own occurrence-aware IDs; don't collapse two real identical rows.
                    val existing = if (entry.dateOnly) null else
                        dao.getByTimeRangeOnce(entry.time - 1000, entry.time + 1000, entry.currency)
                            .firstOrNull { it.id !in usedExistingIds && matchesExisting(entry, it) }
                    if (existing != null) {
                        usedExistingIds += existing.id
                        duplicates++
                        continue
                    }
                    val categoryName = categoryAliases[entry.category] ?: entry.category
                    val category = categories.find { it.type == entry.type && it.name == categoryName }?.id
                        ?: SmartCategorizer.categorize(entry.merchant, entry.paymentMethod, entry.note, categories, entry.type)
                    dao.insert(Transaction(
                        amount = entry.amount, type = entry.type, currency = entry.currency,
                        categoryId = category, merchant = entry.merchant, paymentMethod = entry.paymentMethod,
                        note = entry.note, source = entry.source, notificationKey = entry.key,
                        transactionTime = entry.time, excludeFromMonthlyStatistics = entry.excludeMonthly
                    ))
                    added++
                }
                ImportReport(preview.format, added, duplicates, preview.skipped, invalid, issues,
                    error = if (added == 0 && duplicates == 0 && invalid > 0) "未导入任何账单，请核对异常原因。" else null,
                    currencies = preview.entries.map { it.currency }.toSet())
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ImportReport(error = e.message ?: "导入失败，本批次未保存") }
    }

    internal fun matchesExisting(entry: BillCsvEntry, existing: Transaction): Boolean =
        !entry.dateOnly && kotlin.math.abs(existing.transactionTime - entry.time) <= 1000 &&
            !existing.notificationKey.orEmpty().startsWith("csv:") &&
            existing.currency == entry.currency && existing.type == entry.type &&
            CurrencyUtil.toCents(existing.amount) == CurrencyUtil.toCents(entry.amount) &&
            (existing.merchant ?: "") == (entry.merchant ?: "")

    suspend fun restoreDetailed(context: Context, entry: BackupStorage.Entry): ImportReport = withContext(Dispatchers.IO) {
        try {
            val input = entry.contentUri?.let { context.contentResolver.openInputStream(it) }
                ?: entry.file?.inputStream() ?: error("无法打开备份文件")
            val preview = input.use { BillCsvParser.parse(readText(it), BillCsvFormat.BSOUL, "CNY") }
            importPreview(context, preview)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ImportReport(error = e.message ?: "备份文件无效") }
    }

    suspend fun restore(context: Context, fileName: String): Int {
        val entry = withContext(Dispatchers.IO) { BackupStorage.listBackups(context).firstOrNull { it.fileName == fileName } }
            ?: return -1
        return restoreFromEntry(context, entry)
    }

    suspend fun restoreFromEntry(context: Context, entry: BackupStorage.Entry): Int {
        val report = restoreDetailed(context, entry)
        return if (report.error == null) report.added else -1
    }

    private val categoryAliases = mapOf(
        "\u9910\u996e\u7f8e\u98df" to "\u9910\u996e", "\u4ea4\u901a\u51fa\u884c" to "\u4ea4\u901a",
        "\u670d\u9970\u88c5\u626e" to "\u8d2d\u7269", "\u6570\u7801\u7535\u5668" to "\u8d2d\u7269",
        "\u65e5\u7528\u767e\u8d27" to "\u65e5\u7528", "\u6587\u5316\u4f11\u95f2" to "\u5a31\u4e50",
        "\u533b\u7597\u5065\u5eb7" to "\u533b\u7597", "\u6559\u80b2\u57f9\u8bad" to "\u6559\u80b2"
    )
}
