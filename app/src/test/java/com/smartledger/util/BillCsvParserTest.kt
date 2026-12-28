package com.smartledger.util

import com.smartledger.data.db.entity.Transaction
import org.junit.Assert.*
import org.junit.Test

class BillCsvParserTest {
    private fun csv(vararg cells: String) = cells.joinToString(",") { "\"${it.replace("\"", "\"\"")}\"" }
    private val wxHeader = "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注,"
    private fun wx(amount: String = "¥12.50", direction: String = "支出", status: String = "支付成功", id: String = "WX-TEST-1", merchant: String = "测试商户") =
        csv("2026-12-28 12:34:56", "商户消费", merchant, "测试商品", direction, amount, "零钱", status, id, "M-TEST", "", "")
    private val nativeHeader = "日期,时间,类型,金额,分类,商户,支付方式,备注,来源,不计入月度统计,币种,导入标识"

    @Test fun wechatPreambleAndTrailingComma() {
        val result = BillCsvParser.parse("微信支付账单明细\n测试导出说明\n\n$wxHeader\n${wx()}")
        val entry = result.entries.single()
        assertEquals("微信账单", result.format)
        assertEquals(12.5, entry.amount, 0.001)
        assertEquals("CNY", entry.currency)
        assertEquals("微信", entry.paymentMethod)
        assertEquals("expense", entry.type)
    }

    @Test fun nativeBackupPreservesCurrencyExclusionAndImportIdentity() {
        val row = csv("2026-12-28", "12:34:56", "支出", "20.00", "教育", "TEST", "ANZ Plus", "a, b\nquoted \"note\"", "导入", "是", "AUD", "csv:id:original")
        val entry = BillCsvParser.parse("$nativeHeader\n$row", bankCurrency = "USD").entries.single()
        assertEquals("AUD", entry.currency)
        assertTrue(entry.excludeMonthly)
        assertEquals("csv:id:original", entry.key)
        assertEquals("a, b\nquoted \"note\"", entry.note)
    }

    @Test fun legacyNativeBackupRemainsCny() {
        val text = "日期,时间,类型,金额,分类,商户,支付方式,备注,来源\n2026-12-28,10:00:00,收入,10,工资,TEST,银行卡,,手动"
        assertEquals("CNY", BillCsvParser.parse(text, bankCurrency = "AUD").entries.single().currency)
    }

    @Test fun alipayReorderedColumnsAndGbk() {
        val header = "收/支,交易对方,对方账号,商品说明,收/付款方式,金额,交易状态,交易分类,交易订单号,商家订单号,交易时间,备注,"
        val row = csv("支出", "测试交通", "***", "测试车票", "余额宝", "1,234.50", "交易成功", "交通出行", "ALI-TEST", "M-TEST", "2026/12/28 09:00:00", "", "")
        val text = "电子客户回单\n$header\n$row"
        val decoded = BillCsvParser.decode(text.toByteArray(charset("GB18030")))
        val entry = BillCsvParser.parse(decoded).entries.single()
        assertEquals("支付宝", entry.paymentMethod)
        assertEquals(1234.5, entry.amount, 0.001)
        assertEquals("交通出行", entry.category)
    }

    @Test fun incompleteAndNeutralTransactionsAreSkipped() {
        val result = BillCsvParser.parse("$wxHeader\n${wx(status = "支付失败")}\n${wx(direction = "不计收支")}\n${wx(status = "待支付")}")
        assertTrue(result.entries.isEmpty())
        assertEquals(3, result.skipped)
    }

    @Test fun unknownStatusDoesNotBecomeAnExpense() {
        val result = BillCsvParser.parse("$wxHeader\n${wx(status = "未知新状态")}")
        assertEquals(1, result.invalid)
        assertTrue(result.entries.isEmpty())
    }

    @Test fun refundIsIncomeAndUsesRefundCategory() {
        val entry = BillCsvParser.parse("$wxHeader\n${wx(direction = "收入", status = "退款成功")}").entries.single()
        assertEquals("income", entry.type)
        assertEquals("退款", entry.category)
    }

    @Test fun signedBankAmountsAndDateOnly() {
        val result = BillCsvParser.parse("Date,Amount,Description,Balance\n28/12/2026,-20.00,TEST SHOP,100.00\n28/12/2026,30.00,TEST INCOME,130.00", bankCurrency = "AUD")
        assertEquals(listOf("expense", "income"), result.entries.map { it.type })
        assertTrue(result.entries.all { it.currency == "AUD" && it.dateOnly })
        assertEquals(listOf(20.0, 30.0), result.entries.map { it.amount })
    }

    @Test fun headerlessCommBankRequiresExplicitSelection() {
        val text = "28/12/2026,-20.00,TEST SHOP,100.00"
        assertThrows(IllegalArgumentException::class.java) { BillCsvParser.parse(text) }
        val entry = BillCsvParser.parse(text, BillCsvFormat.COMMBANK, "AUD").entries.single()
        assertEquals("CommBank", entry.paymentMethod)
        assertEquals("expense", entry.type)
    }

    @Test fun debitCreditColumnsAndChineseCurrency() {
        val text = "交易日期,摘要,借方发生额,贷方发生额,币种\n20261228,测试支出,20,,人民币\n20261228,测试收入,,30,澳元\n20261228,冲突,10,10,人民币"
        val result = BillCsvParser.parse(text)
        assertEquals(listOf("CNY", "AUD"), result.entries.map { it.currency })
        assertEquals(listOf("expense", "income"), result.entries.map { it.type })
        assertEquals(1, result.invalid)
    }

    @Test fun explicitDirectionOverridesUnsignedBankAmount() {
        val result = BillCsvParser.parse("交易时间,交易对方,收支方向,交易金额,币种\n2026-12-28 12:00:00,TEST,支出,20,CNY\n2026-12-28 12:00:01,TEST,收入,-20,CNY")
        assertEquals("expense", result.entries.single().type)
        assertEquals(1, result.invalid)
    }

    @Test fun invalidDatesAndAmountsAreNotReplacedWithToday() {
        val result = BillCsvParser.parse("Date,Amount,Description\n31/02/2026,-20,TEST\n28/12/2026,NaN,TEST\n28/12/2026,12.345,TEST\n28/12/2026,0,TEST", bankCurrency = "AUD")
        assertEquals(3, result.invalid)
        assertEquals(1, result.skipped)
        assertTrue(result.entries.isEmpty())
    }

    @Test fun unknownAndConflictingCurrenciesAreInvalid() {
        val result = BillCsvParser.parse("Date,Amount,Description,Currency\n28/12/2026,-20,TEST,JPY\n28/12/2026,A\$20,TEST,USD")
        assertEquals(2, result.invalid)
        assertTrue(result.entries.isEmpty())
    }

    @Test fun bareDollarRequiresDollarCurrencyChoice() {
        val text = "Date,Amount,Description\n28/12/2026,-\$20.00,TEST"
        assertEquals(1, BillCsvParser.parse(text).invalid)
        assertEquals(20.0, BillCsvParser.parse(text, bankCurrency = "AUD").entries.single().amount, 0.001)
    }

    @Test fun repeatedRowsKeepDistinctOccurrenceKeysAndRepeatImportIsStable() {
        val text = "Date,Amount,Description\n28/12/2026,-20,TEST\n28/12/2026,-20,TEST"
        val first = BillCsvParser.parse(text, bankCurrency = "AUD").entries
        assertEquals(2, first.map { it.key }.toSet().size)
        assertEquals(first.map { it.key }, BillCsvParser.parse(text, bankCurrency = "AUD").entries.map { it.key })
    }

    @Test fun platformTransactionIdIsStableAcrossColumnOrder() {
        val first = BillCsvParser.parse("$wxHeader\n${wx()}").entries.single()
        val other = "交易单号,当前状态,金额(元),收/支,商品,交易对方,交易类型,交易时间,支付方式,备注,商户单号\nWX-TEST-1,支付成功,12.50,支出,测试商品,测试商户,商户消费,2026-12-28 12:34:56,零钱,,M-TEST"
        assertEquals(first.key, BillCsvParser.parse(other).entries.single().key)
    }

    @Test fun nativeSavedOccurrenceKeyDoesNotGainAnotherSuffix() {
        val row = csv("2026-12-28", "10:00:00", "支出", "20", "其他", "TEST", "银行卡", "", "导入", "否", "CNY", "csv:row:previous:2")
        assertEquals("csv:row:previous:2", BillCsvParser.parse("$nativeHeader\n$row").entries.single().key)
    }

    @Test fun malformedQuotesAndExtraColumnsCannotShiftAmounts() {
        assertThrows(IllegalArgumentException::class.java) { BillCsvParser.parse("Date,Amount,Description\n28/12/2026,-20,\"unfinished") }
        val result = BillCsvParser.parse("Date,Amount,Description,Balance\n28/12/2026,-1,234.00,TEST,100")
        assertEquals(1, result.invalid)
        assertTrue(result.entries.isEmpty())
    }

    @Test fun utf8BomUtf16AndBinaryChecks() {
        val text = "$wxHeader\n${wx()}"
        assertTrue(BillCsvParser.decode(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + text.toByteArray()).startsWith("交易时间"))
        assertEquals(text, BillCsvParser.decode(text.toByteArray(charset("UTF-16"))))
        assertThrows(IllegalArgumentException::class.java) { BillCsvParser.decode("PK archive".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { BillCsvParser.decode("%PDF file".toByteArray()) }
    }

    @Test fun tabSeparatedBankExport() {
        val entry = BillCsvParser.parse("Transaction Date\tAmount\tDescription\n28/12/2026\t-10.00\tTEST", bankCurrency = "AUD").entries.single()
        assertEquals(10.0, entry.amount, 0.001)
    }

    @Test fun notificationDedupNeverMatchesOtherCurrenciesOrDateOnlyRecords() {
        val entry = BillCsvParser.parse("$wxHeader\n${wx()}").entries.single()
        val tx = Transaction(amount = 12.5, type = "expense", currency = "CNY", merchant = "测试商户", source = "auto", transactionTime = entry.time)
        assertTrue(CsvImporter.matchesExisting(entry, tx))
        assertFalse(CsvImporter.matchesExisting(entry, tx.copy(currency = "AUD")))
        assertFalse(CsvImporter.matchesExisting(entry.copy(dateOnly = true), tx))
        assertFalse(CsvImporter.matchesExisting(entry, tx.copy(notificationKey = "csv:row:other:1")))
        assertFalse(CsvImporter.matchesExisting(entry, tx.copy(transactionTime = entry.time + 2000)))
    }
}
