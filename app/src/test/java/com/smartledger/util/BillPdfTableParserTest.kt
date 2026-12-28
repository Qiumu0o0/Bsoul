package com.smartledger.util

import org.junit.Assert.*
import org.junit.Test

class BillPdfTableParserTest {
    private fun line(y: Float, vararg fields: Pair<Float, String>): PdfBillLine = PdfBillLine(
        fields.flatMap { (x, text) -> text.mapIndexed { i, c -> PdfBillGlyph(c.toString(), x + i * 5, y, 5f) } }.sortedBy { it.x }
    )
    private fun header(y: Float = 50f) = line(y, 30f to "Date", 140f to "Transaction", 350f to "Debit", 430f to "Credit", 510f to "Balance")
    private fun row(y: Float = 70f, date: String = "28/12/2026", description: String = "TEST SHOP", debit: String = "20.00", credit: String = "", balance: String = "1000.00") =
        line(y, 30f to date, 140f to description, 330f to debit, 430f to credit, 510f to balance)
    private fun parse(vararg lines: PdfBillLine) = BillPdfTableParser.parse(listOf(lines.toList()), "AUD")

    @Test fun emptyCreditColumnAndBalanceAreNotExpenses() {
        val result = parse(header(), row(), row(90f, debit = "", credit = "30.00"))
        assertEquals(listOf("expense", "income"), result.entries.map { it.type })
        assertEquals(listOf(20.0, 30.0), result.entries.map { it.amount })
        assertTrue(result.entries.all { it.currency == "AUD" && it.dateOnly })
    }

    @Test fun openingAndClosingBalancesAreNotTransactions() {
        val result = parse(header(), row(description = "OPENING BALANCE", debit = ""), row(90f), row(110f, description = "Closing balance", debit = ""))
        assertEquals(1, result.entries.size)
        assertEquals(2, result.skipped)
    }

    @Test fun balanceOnlyRowDoesNotBecomeAnAmount() {
        val result = parse(header(), row(debit = ""))
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.invalid)
        assertTrue(result.issues.single().contains("第 1 页，第 2 行"))
    }

    @Test fun signedAmountLayout() {
        val header = line(50f, 30f to "Transaction Date", 170f to "Description", 380f to "Amount", 510f to "Balance")
        val result = parse(header, line(70f, 30f to "28/12/2026", 170f to "TEST", 380f to "-12.50", 510f to "9999.99"))
        assertEquals(12.5, result.entries.single().amount, 0.001)
        assertEquals("expense", result.entries.single().type)
    }

    @Test fun missingYearRequiresExplicitUserInput() {
        val lines = listOf(header(), row(date = "28 Dec"))
        assertEquals(1, BillPdfTableParser.parse(listOf(lines), "AUD").invalid)
        val result = BillPdfTableParser.parse(listOf(lines), "AUD", 2026)
        assertEquals(1, result.entries.size)
        assertTrue(result.warnings.any { it.contains("2026") })
    }

    @Test fun invalidDatesRemainInvalidWithYearSelected() {
        val result = BillPdfTableParser.parse(listOf(listOf(header(), row(date = "31 Feb"))), "AUD", 2026)
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.invalid)
    }

    @Test fun datesAreNotCarriedForwardToMissingDateAmountRows() {
        val result = parse(header(), row(), row(90f, date = "", description = "UNKNOWN"))
        assertEquals(1, result.entries.size)
        assertEquals(1, result.invalid)
    }

    @Test fun continuationLinePreservesMerchantDetails() {
        val result = parse(header(), row(), line(82f, 140f to "SYDNEY TEST"))
        assertEquals("TEST SHOP SYDNEY TEST", result.entries.single().merchant)
    }

    @Test fun repeatedPageHeadersDoNotDuplicateOrMergeTransactions() {
        val pages = listOf(listOf(header(), row()), listOf(header(), row()))
        val result = BillPdfTableParser.parse(pages, "AUD")
        assertEquals(2, result.entries.size)
        assertEquals(2, result.entries.map { it.key }.toSet().size)
        assertEquals(result.entries.map { it.key }, BillPdfTableParser.parse(pages, "AUD").entries.map { it.key })
    }

    @Test fun layoutChangesCannotSilentlyDropAmountRows() {
        val single = line(50f, 30f to "Date", 140f to "Description", 380f to "Amount")
        assertThrows(IllegalArgumentException::class.java) {
            BillPdfTableParser.parse(listOf(listOf(header(), row()), listOf(single)), "AUD")
        }
    }

    @Test fun pagesWithoutTablesProduceVisibleWarnings() {
        val result = BillPdfTableParser.parse(listOf(listOf(line(30f, 30f to "COVER PAGE")), listOf(header(), row())), "AUD")
        assertEquals(1, result.entries.size)
        assertTrue(result.warnings.any { it.contains("1") && it.contains("未找到") })
    }

    @Test fun noRecognizableTableFails() {
        assertThrows(IllegalArgumentException::class.java) { parse(line(30f, 30f to "Account balance 123.45")) }
    }

    @Test fun conflictingDebitCreditAmountsAreRejected() {
        val result = parse(header(), row(credit = "5.00"))
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.invalid)
        assertTrue(result.issues.single().contains("第 1 页，第 2 行"))
    }

    @Test fun invalidYearIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { BillPdfTableParser.parse(listOf(listOf(header(), row())), "AUD", 26) }
    }

    @Test fun glyphOrderingAndSmallBaselineDifferencesAreHandled() {
        val original = row()
        val mixed = original.glyphs.mapIndexed { i, glyph -> glyph.copy(y = glyph.y + if (i % 2 == 0) 0.4f else 0f) }.reversed()
        val lines = BillPdfTableParser.lines(header().glyphs + mixed)
        assertEquals(2, lines.size)
        assertEquals(20.0, BillPdfTableParser.parse(listOf(lines), "AUD").entries.single().amount, 0.001)
    }

    @Test fun chineseHeadersKeepDebitAndCreditSeparate() {
        val header = line(50f, 30f to "交易日期", 140f to "摘要", 350f to "借方金额", 430f to "贷方金额", 510f to "余额")
        val result = BillPdfTableParser.parse(listOf(listOf(header, row())), "CNY")
        assertEquals("CNY", result.entries.single().currency)
        assertEquals("expense", result.entries.single().type)
        assertEquals(20.0, result.entries.single().amount, 0.001)
    }

    @Test fun openingBalanceWithoutDateDoesNotHideFollowingTransactions() {
        val result = parse(header(), row(date = "", description = "Opening balance", debit = ""), row(90f))
        assertEquals(1, result.entries.size)
        assertEquals(20.0, result.entries.single().amount, 0.001)
        assertEquals(1, result.skipped)
    }
}
