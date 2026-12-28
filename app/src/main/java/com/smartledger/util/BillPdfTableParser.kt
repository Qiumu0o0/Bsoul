package com.smartledger.util

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

/** Coordinates are PDF points, with y increasing down the page. Keep empty numeric columns. */
data class PdfBillGlyph(val text: String, val x: Float, val y: Float, val width: Float)
data class PdfBillLine(val glyphs: List<PdfBillGlyph>) {
    val y: Float get() = glyphs.first().y
    fun text(): String = glyphs.joinToString("") { it.text }
}

/** Conservative transaction-table reader. It never uses statement balances as transaction amounts. */
object BillPdfTableParser {
    private data class Word(val text: String, val left: Float, val right: Float)
    private data class Column(val name: String, val left: Float, val right: Float)
    private data class Pending(val cells: MutableMap<String, String>, val page: Int, val line: Int)
    private val aliases = mapOf(
        "date" to listOf("date", "transactiondate", "postingdate", "日期", "交易日期", "交易时间", "记账日期"),
        "description" to listOf("transaction", "transactions", "description", "details", "transactiondetails", "摘要", "交易摘要", "交易描述", "交易对方", "商户", "商品说明"),
        "debit" to listOf("debit", "debits", "withdrawal", "withdrawals", "moneyout", "debitamount", "借方发生额", "借方金额", "支出金额", "支出"),
        "credit" to listOf("credit", "credits", "deposit", "deposits", "moneyin", "creditamount", "贷方发生额", "贷方金额", "收入金额", "收入"),
        "amount" to listOf("amount", "transactionamount", "金额", "交易金额", "金额(元)"),
        "balance" to listOf("balance", "余额", "账户余额"),
        "direction" to listOf("type", "direction", "收/支", "收支方向", "借贷标志"),
        "currency" to listOf("currency", "currencycode", "币种", "货币"),
        "reference" to listOf("reference", "transactionid", "交易单号", "交易流水号", "流水号")
    )
    private fun normalize(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[\\s_]+"), "")
        .replace('（', '(').replace('）', ')')

    fun lines(glyphs: List<PdfBillGlyph>): List<PdfBillLine> {
        val rows = mutableListOf<MutableList<PdfBillGlyph>>()
        glyphs.filter { it.text.isNotEmpty() }.sortedBy { it.y }.forEach { glyph ->
            val last = rows.lastOrNull()
            if (last != null && abs(last.first().y - glyph.y) <= 2f) last += glyph
            else rows += mutableListOf(glyph)
        }
        return rows.map { PdfBillLine(it.sortedBy { glyph -> glyph.x }) }
    }

    private fun words(line: PdfBillLine): List<Word> {
        val result = mutableListOf<Word>()
        var text = StringBuilder()
        var left = 0f
        var right = 0f
        fun finish() {
            if (text.isNotEmpty()) result += Word(text.toString(), left, right)
            text = StringBuilder()
        }
        for (glyph in line.glyphs) {
            if (glyph.text.isBlank()) { finish(); continue }
            if (text.isNotEmpty() && glyph.x - right > 2.5f) finish()
            if (text.isEmpty()) left = glyph.x
            text.append(glyph.text)
            right = glyph.x + glyph.width
        }
        finish()
        return result
    }

    private fun columns(line: PdfBillLine): List<Column>? {
        val words = words(line)
        val columns = mutableListOf<Column>()
        var i = 0
        while (i < words.size) {
            var found: Column? = null
            var consumed = 1
            for (length in minOf(3, words.size - i) downTo 1) {
                val value = normalize(words.subList(i, i + length).joinToString("") { it.text })
                val name = aliases.entries.firstOrNull { value in it.value }?.key ?: continue
                found = Column(name, words[i].left, words[i + length - 1].right)
                consumed = length
                break
            }
            if (found != null) columns += found
            i += consumed
        }
        val names = columns.map { it.name }
        if (names.size != names.toSet().size || "date" !in names || "description" !in names) return null
        if (!("amount" in names || ("debit" in names && "credit" in names))) return null
        if ("amount" in names && ("debit" in names || "credit" in names)) return null
        return columns
    }

    private fun cells(line: PdfBillLine, columns: List<Column>): MutableMap<String, String> {
        val boundaries = columns.zipWithNext { a, b -> (a.right + b.left) / 2 }
        return columns.mapIndexed { index, col ->
            val glyphs = line.glyphs.filter { glyph ->
                val middle = glyph.x + glyph.width / 2
                middle >= (boundaries.getOrNull(index - 1) ?: Float.NEGATIVE_INFINITY) &&
                    middle < (boundaries.getOrNull(index) ?: Float.POSITIVE_INFINITY)
            }
            val value = StringBuilder()
            var end: Float? = null
            glyphs.forEach {
                if (end != null && it.x - end!! > 2.5f && value.isNotEmpty() && value.last() != ' ') value.append(' ')
                value.append(it.text)
                end = it.x + it.width
            }
            col.name to value.toString().trim()
        }.toMap().toMutableMap()
    }

    private fun summary(text: String): Boolean = Regex(
        "^(?:opening balance|closing balance|balance (?:brought|carried) forward|brought forward|carried forward|total (?:debits|credits|withdrawals|deposits|transactions)|期初余额|期末余额|上期余额|结转余额|合计|本页合计|累计)",
        RegexOption.IGNORE_CASE
    ).containsMatchIn(text.trim())

    private fun date(value: String, year: Int?): String {
        val clean = value.trim().replace(Regex("\\s+"), " ")
        val formats = listOf("uuuu-M-d", "uuuu/M/d", "d/M/uuuu", "d-M-uuuu", "d MMM uuuu", "d MMMM uuuu", "uuuu年M月d日", "uuuuMMdd")
        for (pattern in formats) {
            try {
                return LocalDate.parse(clean, DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                    .withResolverStyle(ResolverStyle.STRICT)).toString()
            } catch (_: java.time.DateTimeException) { }
        }
        // Some statements show '28 Dec'. Never silently assume the current year.
        if (year != null) {
            for (pattern in listOf("d MMM uuuu", "dMMM uuuu", "d/M uuuu", "d-M uuuu")) {
                try {
                    return LocalDate.parse("$clean $year", DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                        .withResolverStyle(ResolverStyle.STRICT)).toString()
                } catch (_: java.time.DateTimeException) { }
            }
        }
        throw IllegalArgumentException("日期无效；省略年份的账单请填写年份，跨年账单需使用完整日期")
    }

    fun parse(pages: List<List<PdfBillLine>>, currency: String, missingYear: Int? = null): BillCsvPreview {
        require(missingYear == null || missingYear in 1900..2200) { "年份应为 1900 至 2200 的四位数字" }
        require(pages.isNotEmpty()) { "PDF 没有页面" }
        val rows = mutableListOf<Pending>()
        var skipped = 0
        var invalid = 0
        val issues = mutableListOf<String>()
        var headerPages = 0
        var numericLayout: Set<String>? = null
        val ignoredPages = mutableListOf<Int>()
        fun issue(page: Int, line: Int, reason: String) {
            invalid++
            if (issues.size < 5) issues += "第 $page 页，第 $line 行：$reason"
        }
        for ((pageIndex, lines) in pages.withIndex()) {
            var table: List<Column>? = null
            var pending: Pending? = null
            var lastY = 0f
            var hasHeader = false
            fun flush() { pending?.let { rows += it }; pending = null }
            for ((lineIndex, line) in lines.withIndex()) {
                val header = columns(line)
                if (header != null) {
                    val layout = header.map { it.name }.filter { it in listOf("amount", "debit", "credit") }.toSet()
                    require(numericLayout == null || numericLayout == layout) { "PDF 各表格金额列不一致，请分别导入" }
                    numericLayout = layout
                    flush(); table = header; hasHeader = true; continue
                }
                val active = table ?: continue
                val cells = cells(line, active)
                val dateText = cells["date"].orEmpty()
                val description = cells["description"].orEmpty()
                if (summary(description) || summary(dateText)) {
                    flush(); skipped++
                    val label = if (summary(description)) description else dateText
                    if (!Regex("^(?:opening balance|balance brought forward|brought forward|期初余额|上期余额)",
                            RegexOption.IGNORE_CASE).containsMatchIn(label.trim())) table = null
                    continue
                }
                val hasAmount = listOf("debit", "credit", "amount").any { !cells[it].isNullOrBlank() }
                if (dateText.isNotBlank() && dateText.first().isDigit()) {
                    flush()
                    try {
                        cells["date"] = date(dateText, missingYear)
                        require(description.isNotBlank()) { "缺少交易摘要" }
                        require(hasAmount) { "缺少交易金额" }
                        pending = Pending(cells, pageIndex + 1, lineIndex + 1)
                    } catch (e: IllegalArgumentException) { issue(pageIndex + 1, lineIndex + 1, e.message.orEmpty()) }
                } else if (hasAmount) {
                    flush()
                    issue(pageIndex + 1, lineIndex + 1, "金额行缺少可识别的完整日期，未自动沿用上一行日期")
                } else if (dateText.isBlank() && description.isNotBlank() && pending != null && line.y - lastY <= 18f) {
                    pending?.let { it.cells["description"] = it.cells["description"].orEmpty() + " " + description }
                } else {
                    flush()
                    if (line.y - lastY > 24f) table = null
                }
                lastY = line.y
            }
            flush()
            if (hasHeader) headerPages++ else ignoredPages += pageIndex + 1
        }
        require(headerPages > 0) { "未识别到 PDF 交易表格；需要日期、摘要及金额或借贷列。扫描件暂不支持，请使用 CSV 或可复制文字的 PDF" }
        val headers = listOf("date", "description", "debit", "credit", "amount", "direction", "currency", "reference")
        // Preserve the original numeric layout rather than introducing empty debit/credit columns.
        val selected = headers.filter { name -> rows.any { name in it.cells } }
        val stableHeaders = if (selected.isEmpty()) listOf("date", "description", "amount") else selected
        fun csv(values: List<String>) = values.joinToString(",") { "\"${it.replace("\"", "\"\"")}\"" }
        val warnings = mutableListOf("请核对币种和收支方向；PDF 与 CSV 或支付平台账单重叠时可能重复入账。")
        if (missingYear != null) warnings += "省略年份的日期统一使用 $missingYear 年；此设置不适用于跨年账单。"
        if (ignoredPages.isNotEmpty()) warnings += "第 ${ignoredPages.joinToString("、")} 页未找到交易表头，未导入这些页面。"
        val combined = buildString {
            appendLine(csv(stableHeaders))
            rows.forEach { row -> appendLine(csv(stableHeaders.map { row.cells[it].orEmpty() })) }
        }
        val preview = BillCsvParser.parse(combined, BillCsvFormat.BANK, currency)
        val pdfIssues = preview.issues.map { message ->
            val prefix = Regex("^第 (\\d+) 条记录：").find(message)
            val original = prefix?.groupValues?.get(1)?.toIntOrNull()?.let { rows.getOrNull(it - 2) }
            if (original == null) message else "第 ${original.page} 页，第 ${original.line} 行：" + message.removePrefix(prefix?.value.orEmpty())
        }
        return preview.copy(format = "PDF 银行账单", skipped = skipped + preview.skipped,
            invalid = invalid + preview.invalid, issues = (issues + pdfIssues).take(5), warnings = warnings)
    }
}
