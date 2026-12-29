package com.smartledger.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.coroutineContext

/** One import path. File contents, rather than names or provider MIME types, decide the parser. */
object BillFileImporter {
    enum class Kind { PDF, CSV }

    fun detect(bytes: ByteArray): Kind {
        require(bytes.isNotEmpty()) { "账单文件为空" }
        require(bytes.size <= BillCsvParser.MAX_BYTES) { "账单文件不能超过 20 MB，请分批导入" }
        if (bytes.take(5).toByteArray().contentEquals("%PDF-".toByteArray())) return Kind.PDF
        val zip = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()
        val ole = bytes.take(4).toByteArray().contentEquals(byteArrayOf(0xd0.toByte(), 0xcf.toByte(), 0x11, 0xe0.toByte()))
        require(!zip && !ole) { "暂不支持 ZIP 或 Excel，请解压后选择 CSV，或选择文字版 PDF" }
        BillCsvParser.decode(bytes) // Reject binary content before attempting table detection.
        return Kind.CSV
    }

    fun parseCsv(bytes: ByteArray, currency: String): BillCsvPreview {
        val text = BillCsvParser.decode(bytes)
        return try {
            BillCsvParser.parse(text, bankCurrency = currency)
        } catch (original: IllegalArgumentException) {
            // A headerless bank layout is accepted only when every row matches all four columns.
            val rows = try { BillCsvParser.records(text, ',') } catch (_: Exception) { throw original }
            val balance = Regex("^[+-]?(?:\\d+|\\d{1,3}(?:,\\d{3})+)(?:\\.\\d{1,2})?$")
            if (rows.isEmpty() || !rows.all {
                    it.size == 4 && it[2].isNotBlank() && !balance.matches(it[2].trim()) && balance.matches(it[3].trim())
                }) throw original
            val header = "Date,Amount,Description,Balance\n"
            val preview = try { BillCsvParser.parse(header + text, BillCsvFormat.BANK, currency) }
                catch (_: IllegalArgumentException) { throw original }
            if (preview.invalid > 0 || preview.entries.isEmpty()) throw original
            val legacy = BillCsvParser.parse(text, BillCsvFormat.COMMBANK, currency)
            preview.copy(format = "银行四列 CSV", entries = preview.entries.mapIndexed { index, entry ->
                entry.copy(alternateKeys = listOf(legacy.entries[index].key))
            }, warnings = preview.warnings +
                "此文件没有表头，已按日期、金额、摘要、余额四列识别；负数为支出，正数为收入，请核对预览。")
        }
    }

    suspend fun previewFromUri(
        context: Context, uri: Uri, currency: String, yearText: String = "", password: String = ""
    ): Result<BillCsvPreview> = withContext(Dispatchers.IO) {
        try {
            val output = ByteArrayOutputStream()
            requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开账单文件" }.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= BillCsvParser.MAX_BYTES) { "账单文件不能超过 20 MB，请分批导入" }
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            when (detect(bytes)) {
                Kind.CSV -> Result.success(parseCsv(bytes, currency))
                Kind.PDF -> {
                    val value = yearText.trim()
                    val year = value.takeIf { it.isNotEmpty() }?.toIntOrNull()
                    require(value.isEmpty() || (value.matches(Regex("\\d{4}")) && year != null && year in 1900..2200)) {
                        "PDF 年份应为 1900 至 2200 的四位数字；可在更多选项中修改"
                    }
                    PdfBillImporter.previewBytes(context, bytes, currency, year, password)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
}
