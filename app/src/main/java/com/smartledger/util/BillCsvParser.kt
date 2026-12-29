package com.smartledger.util

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.Charset
import java.security.MessageDigest
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

enum class BillCsvFormat(val label: String) {
    AUTO("自动识别"), BSOUL("Bsoul 备份"), WECHAT("微信账单"), ALIPAY("支付宝账单"),
    BANK("银行 CSV（负数支出、正数收入）"), COMMBANK("CommBank（日期、金额、摘要、余额）");
}

data class BillCsvEntry(
    val time: Long, val amount: Double, val type: String, val currency: String,
    val merchant: String?, val paymentMethod: String?, val note: String?,
    val category: String?, val source: String, val key: String,
    val excludeMonthly: Boolean, val record: Int, val dateOnly: Boolean,
    val alternateKeys: List<String> = emptyList()
)

data class BillCsvPreview(
    val format: String, val entries: List<BillCsvEntry>, val skipped: Int,
    val invalid: Int, val issues: List<String>, val warnings: List<String> = emptyList()
)

/** Header-based, local-only CSV parsing. No database writes and no lenient date fallback. */
object BillCsvParser {
    const val MAX_BYTES = 20 * 1024 * 1024
    private const val MAX_RECORDS = 50_000
    private fun clean(value: String) = value.trim().removePrefix("\uFEFF").trim()
    private fun header(value: String) = clean(value).lowercase(Locale.ROOT)
        .replace("（", "(").replace("）", ")").replace(Regex("[\\s_]+"), "")

    fun decode(bytes: ByteArray): String {
        require(bytes.size <= MAX_BYTES) { "CSV 文件不能超过 20 MB" }
        require(!(bytes.size > 1 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()) &&
            !bytes.take(4).toByteArray().contentEquals("%PDF".toByteArray())) { "请选择解压后的 CSV 文件，不支持 ZIP、Excel 或 PDF" }
        val encodings = when {
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> listOf("UTF-16")
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> listOf("UTF-16")
            else -> listOf("UTF-8", "GB18030")
        }
        for (encoding in encodings) {
            try {
                val text = Charset.forName(encoding).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
                require(!text.contains('\u0000')) { "文件不是可识别的 CSV 文本" }
                return text
            } catch (_: java.nio.charset.CharacterCodingException) { }
        }
        error("无法识别文件编码，请使用 UTF-8 或 GBK/GB18030 CSV")
    }

    /** Handles escaped quotes, quoted delimiters and quoted newlines. */
    internal fun records(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var closed = false
        var i = 0
        fun endField() { row += clean(field.toString()); field.setLength(0); closed = false }
        fun endRow() {
            endField()
            if (row.any { it.isNotBlank() }) rows += row
            require(rows.size <= MAX_RECORDS) { "CSV 记录过多，请分批导入（每批最多 50,000 条）" }
            row = mutableListOf()
        }
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (text.getOrNull(i + 1) == '"') { field.append('"'); i++ }
                    else { quoted = false; closed = true }
                } else field.append(c)
            } else when {
                c == delimiter -> endField()
                c == '\n' -> endRow()
                c == '\r' -> { endRow(); if (text.getOrNull(i + 1) == '\n') i++ }
                c == '"' && field.isBlank() && !closed -> { field.setLength(0); quoted = true }
                closed && !c.isWhitespace() -> error("CSV 引号后有无效内容，请检查文件格式")
                !closed -> field.append(c)
            }
            i++
        }
        require(!quoted) { "CSV 引号未闭合，文件可能被截断" }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    private class Columns(values: List<String>) {
        val names = values.map(::header)
        fun index(vararg aliases: String): Int = aliases.firstNotNullOfOrNull { alias ->
            names.indexOf(header(alias)).takeIf { it >= 0 }
        } ?: -1
        fun has(vararg aliases: String) = index(*aliases) >= 0
        fun get(row: List<String>, vararg aliases: String) = row.getOrNull(index(*aliases)).orEmpty().trim()
    }

    private fun detect(c: Columns): BillCsvFormat? {
        if (c.has("日期") && c.has("时间") && c.has("类型") && c.has("金额") && c.has("商户") && c.has("来源")) return BillCsvFormat.BSOUL
        if (c.has("交易时间") && c.has("收/支", "收/支/其他") && c.has("交易类型") && c.has("当前状态") && c.has("金额(元)", "金额")) return BillCsvFormat.WECHAT
        if (c.has("交易时间", "交易创建时间") && c.has("收/支", "收/支出") && c.has("交易状态") && c.has("金额", "金额(元)") && c.has("交易对方")) return BillCsvFormat.ALIPAY
        if (c.has("日期", "交易日期", "交易时间", "记账日期", "date", "transaction date", "posting date") &&
            c.has("摘要", "描述", "交易摘要", "交易描述", "description", "details", "transaction details", "交易对方", "对方户名") &&
            (c.has("金额", "交易金额", "发生额", "amount", "transaction amount") ||
                c.has("借方金额", "借方发生额", "支出金额", "借记金额", "debit", "debit amount") ||
                c.has("贷方金额", "贷方发生额", "收入金额", "贷记金额", "credit", "credit amount"))) return BillCsvFormat.BANK
        return null
    }

    fun parse(text: String, requested: BillCsvFormat = BillCsvFormat.AUTO, bankCurrency: String = "CNY"): BillCsvPreview {
        require(LedgerCurrency.entries.any { it.name == bankCurrency }) { "请选择有效币种" }
        var rows: List<List<String>>? = null
        var columns: Columns? = null
        var format: BillCsvFormat? = null
        var start = 0
        var parseError: Exception? = null
        var parsedText = false
        for (delimiter in listOf(',', '\t', ';')) {
            val candidate = try { records(text, delimiter) } catch (e: IllegalArgumentException) { parseError = e; continue }
            catch (e: IllegalStateException) { parseError = e; continue }
            parsedText = true
            for ((i, row) in candidate.withIndex()) {
                val c = Columns(row)
                val found = detect(c) ?: continue
                if (requested != BillCsvFormat.AUTO && requested != found &&
                    !(requested == BillCsvFormat.COMMBANK && found == BillCsvFormat.BANK)) continue
                rows = candidate; columns = c; format = found; start = i + 1; break
            }
            if (rows != null) break
        }
        if (rows == null && requested == BillCsvFormat.COMMBANK) {
            val candidate = records(text, ',')
            require(candidate.isNotEmpty() && candidate.all { it.size == 4 }) { "CommBank 无表头布局应为 4 列：日期、金额、摘要、余额" }
            rows = candidate; columns = Columns(listOf("date", "amount", "description", "balance")); format = BillCsvFormat.BANK
        }
        require(rows != null && columns != null && format != null) {
            if (!parsedText) parseError?.message ?: "CSV 格式无效"
            else "未识别到支持的明细表头；请检查账单格式或无表头银行文件的列顺序"
        }
        val c = columns
        val f = format
        val entries = mutableListOf<BillCsvEntry>()
        val issues = mutableListOf<String>()
        var skipped = 0
        var invalid = 0
        val occurrences = mutableMapOf<String, Int>()
        for (i in start until rows.size) {
            val row = rows[i]
            if (row == c.names || row.firstOrNull().orEmpty().matches(Regex("[-=]{4,}.*"))) continue
            try {
                val entry = parseRow(row, c, f, bankCurrency, requested == BillCsvFormat.COMMBANK, i + 1)
                if (entry == null) { skipped++; continue }
                val key = if (entry.key.startsWith("csv:id:") || entry.key.startsWith("csv:saved:")) {
                    entry.key.removePrefix("csv:saved:")
                } else {
                    val occurrence = occurrences.getOrDefault(entry.key, 0) + 1
                    occurrences[entry.key] = occurrence
                    "${entry.key}:$occurrence"
                }
                entries += entry.copy(key = key)
            } catch (e: IllegalArgumentException) {
                invalid++
                if (issues.size < 5) issues += "第 ${i + 1} 条记录：${e.message}"
            }
        }
        return BillCsvPreview(if (requested == BillCsvFormat.COMMBANK) "CommBank CSV" else f.label,
            entries, skipped, invalid, issues)
    }

    private fun parseRow(row: List<String>, c: Columns, format: BillCsvFormat, bankCurrency: String, commbank: Boolean, record: Int): BillCsvEntry? {
        fun field(vararg aliases: String) = c.get(row, *aliases)
        val width = c.names.dropLastWhile { it.isBlank() }.size
        require(row.size == width || (row.size == width + 1 && row.last().isBlank())) { "列数与表头不一致，请检查金额或备注中的逗号是否正确加引号" }
        val native = format == BillCsvFormat.BSOUL
        val platform = format in listOf(BillCsvFormat.WECHAT, BillCsvFormat.ALIPAY)
        val state = field("当前状态", "交易状态", "status").lowercase(Locale.ROOT)
        if (Regex("失败|关闭|撤销|待支付|待付款|待确认|处理中|未支付|未付款|作废|declined|failed|pending|cancelled|canceled|scheduled").containsMatchIn(state)) return null
        if (platform) require(listOf("支付成功", "交易成功", "转账成功", "已收钱", "已收款", "对方已收钱", "收款成功", "已到账", "已转账", "退款成功", "已全额退款", "已部分退款", "已退款", "已退还", "已退回", "已存入零钱", "提现成功", "充值成功", "还款成功").any { state.startsWith(it) }) { "交易状态未知，请核对原账单" }
        val direction = field("收/支", "收/支出", "收/支/其他", "收支", "收支类型", "收入/支出", "收支方向", "交易方向", "借贷标志", "类型", "type", "direction").lowercase(Locale.ROOT)
        if (direction in listOf("不计收支", "不计收入支出", "其他", "/", "中性", "neutral", "transfer")) return null
        val explicitType = when (direction) {
            "支出", "付款", "借", "借记", "expense", "debit", "dr", "out" -> "expense"
            "收入", "收款", "贷", "贷记", "income", "credit", "cr", "in" -> "income"
            "" -> null
            else -> throw IllegalArgumentException("无法识别收支方向")
        }
        require(!(native || platform) || explicitType != null) { "缺少收支方向" }
        val suppliedCurrency = field("币种", "货币", "币别", "货币种类", "currency", "currency code")
        val currency = if (suppliedCurrency.isNotBlank()) currencyCode(suppliedCurrency)
            else if (native || platform) "CNY" else bankCurrency
        val debitText = field("借方金额", "借方发生额", "支出金额", "借记金额", "debit", "debit amount")
        val creditText = field("贷方金额", "贷方发生额", "收入金额", "贷记金额", "credit", "credit amount")
        val separate = c.has("借方金额", "借方发生额", "支出金额", "借记金额", "debit", "debit amount", "贷方金额", "贷方发生额", "收入金额", "贷记金额", "credit", "credit amount")
        val amount: BigDecimal
        val type: String
        if (separate) {
            val debit = if (debitText.isBlank() || debitText == "-") BigDecimal.ZERO else money(debitText, currency)
            val credit = if (creditText.isBlank() || creditText == "-") BigDecimal.ZERO else money(creditText, currency)
            require(debit.signum() >= 0 && credit.signum() >= 0 && !(debit.signum() > 0 && credit.signum() > 0)) { "借记、贷记金额冲突" }
            if (debit.signum() == 0 && credit.signum() == 0) return null
            type = if (debit.signum() > 0) "expense" else "income"
            require(explicitType == null || explicitType == type) { "收支方向与借贷列冲突" }
            amount = if (type == "expense") debit else credit
        } else {
            val signed = money(field("金额", "金额(元)", "交易金额", "发生额", "amount", "transaction amount"), currency)
            if (signed.signum() == 0) return null
            require(explicitType != "income" || signed.signum() > 0) { "收入金额不能为负数" }
            type = explicitType ?: if (signed.signum() < 0) "expense" else "income"
            amount = signed.abs()
        }
        require(amount <= BigDecimal("999999999999.99")) { "金额超出支持范围" }
        val date = field("交易时间", "交易创建时间", "交易日期", "记账日期", "日期", "date", "transaction date", "posting date")
        val separateTime = field("时间", "交易时刻", "time")
        val dateTime = if (separateTime.isNotBlank() && !date.contains(':')) "$date $separateTime" else date
        val timestamp = time(dateTime)
        val merchant = field("商户", "交易对方", "对方户名", "对方名称", "merchant", "payee", "摘要", "交易摘要", "交易描述", "描述", "description", "details", "transaction details").takeIf { it.isNotBlank() && it != "/" }
        val method = if (native) field("支付方式") else when (format) {
            BillCsvFormat.WECHAT -> "微信"
            BillCsvFormat.ALIPAY -> "支付宝"
            else -> if (commbank) "CommBank" else field("银行", "bank", "支付方式", "payment method").ifBlank { "银行卡" }
        }
        val product = field("商品", "商品说明", "商品名称")
        val originalNote = field("备注", "note", "notes")
        val channel = if (native) "" else field("支付方式", "收/付款方式", "交易方式")
        val note = listOf(product, originalNote, channel.takeIf { it != method }.orEmpty())
            .filter { it.isNotBlank() && it != "/" }.distinct().joinToString(" · ").ifBlank { null }
        val category = field("分类", "交易分类", "交易类型", "category").ifBlank { null }
        val refund = type == "income" && Regex("退款|退回|\\brefund(?:ed)?\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(listOf(category, product, originalNote, state).joinToString(" "))
        val reference = field("交易单号", "交易订单号", "交易号", "流水号", "交易流水号", "transaction id", "reference")
        val savedKey = if (native) field("导入标识").takeIf { it.startsWith("csv:") && it.length <= 200 } else null
        val platformName = format.name
        val key = when {
            savedKey != null -> "csv:saved:$savedKey"
            reference.isNotBlank() -> "csv:id:" + hash(listOf(platformName, currency, type, method, field("账号", "账户", "账户号", "卡号", "account", "account number"), reference))
            else -> "csv:row:" + hash(listOf(platformName, currency, timestamp.toString(), type, amount.toPlainString(), merchant.orEmpty(), method) +
                c.names.zip(row).sortedBy { it.first }.map { "${it.first}=${it.second}" })
        }
        return BillCsvEntry(timestamp, amount.toDouble(), type, currency, merchant, method.ifBlank { null }, note,
            if (refund) "退款" else category, if (native) when (field("来源")) { "自动" -> "auto"; "短信" -> "sms"; "手动" -> "manual"; else -> "csv" } else "csv",
            key, type == "expense" && field("不计入月度统计").lowercase() in listOf("是", "true", "1"), record, !dateTime.contains(':'))
    }

    private fun currencyCode(raw: String): String {
        val code = mapOf("人民币" to "CNY", "人民币元" to "CNY", "RMB" to "CNY", "澳元" to "AUD", "澳大利亚元" to "AUD",
            "美元" to "USD", "港币" to "HKD", "港元" to "HKD", "欧元" to "EUR", "英镑" to "GBP", "加元" to "CAD",
            "新西兰元" to "NZD", "新加坡元" to "SGD")[raw.uppercase(Locale.ROOT)] ?: raw.uppercase(Locale.ROOT)
        require(LedgerCurrency.entries.any { it.name == code }) { "不支持或无法识别币种" }
        return code
    }

    private fun money(raw: String, currency: String): BigDecimal {
        var value = raw.trim().removePrefix("`").replace(" ", "").replace("\u00a0", "")
        var negative = false
        if (value.startsWith('(') && value.endsWith(')')) { negative = true; value = value.drop(1).dropLast(1) }
        if (value.startsWith('-')) { negative = true; value = value.drop(1) } else value = value.removePrefix("+")
        val marker = Regex("^(CNY|RMB|AUD|USD|NZD|HKD|SGD|CAD|EUR|GBP|AU\\$|A\\$|US\\$|NZ\\$|HK\\$|SG\\$|S\\$|CA\\$|C\\$|[¥￥€£$])", RegexOption.IGNORE_CASE).find(value)?.value
        if (marker != null) {
            val inferred = when (marker.uppercase()) {
                "¥", "￥", "RMB" -> "CNY"; "A$", "AU$" -> "AUD"; "US$" -> "USD"; "NZ$" -> "NZD"
                "HK$" -> "HKD"; "S$", "SG$" -> "SGD"; "C$", "CA$" -> "CAD"; "€" -> "EUR"; "£" -> "GBP"
                "$" -> currency.takeIf { it in listOf("AUD", "USD", "NZD", "CAD", "SGD", "HKD") }
                else -> marker.uppercase()
            }
            require(inferred == currency) { "金额符号与币种不一致，请核对导入币种" }
            value = value.drop(marker.length)
        }
        if (value.startsWith('-')) { require(!negative) { "金额符号无效" }; negative = true; value = value.drop(1) }
        require(value.matches(Regex("(?:\\d+|\\d{1,3}(?:,\\d{3})+)(?:\\.\\d{1,2})?"))) { "金额无效（应为最多两位小数）" }
        val number = BigDecimal(value.replace(",", ""))
        return if (negative) number.negate() else number
    }

    private fun time(value: String): Long {
        try { return OffsetDateTime.parse(value).toInstant().toEpochMilli() } catch (_: java.time.DateTimeException) { }
        val patterns = listOf("uuuu-MM-dd HH:mm:ss", "uuuu/MM/dd HH:mm:ss", "uuuu-MM-dd HH:mm", "uuuu/MM/dd HH:mm", "uuuu-MM-dd'T'HH:mm:ss",
            "uuuu-M-d H:mm:ss", "uuuu/M/d H:mm:ss", "d/M/uuuu H:mm:ss", "d/M/uuuu", "d-M-uuuu", "uuuu-MM-dd", "uuuu/MM/dd", "uuuu-M-d", "uuuu/M/d", "uuuuMMdd", "d MMM uuuu")
        for (pattern in patterns) {
            val formatter = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
            try {
                return if (pattern.contains('H')) LocalDateTime.parse(value, formatter).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                else LocalDate.parse(value, formatter).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            } catch (_: java.time.DateTimeException) { }
        }
        throw IllegalArgumentException("日期无效或格式不支持")
    }

    private fun hash(fields: List<String>): String = MessageDigest.getInstance("SHA-256")
        .digest(fields.joinToString("\u0000").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
