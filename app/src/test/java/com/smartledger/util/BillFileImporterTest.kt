package com.smartledger.util

import org.junit.Assert.*
import org.junit.Test

class BillFileImporterTest {
    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    @Test fun detectsPdfFromItsSignature() {
        assertEquals(BillFileImporter.Kind.PDF, BillFileImporter.detect(bytes("%PDF-1.7\n")))
    }

    @Test fun csvTextAndUtf16AreDetectedWithoutFilenameOrMime() {
        val text = "Date,Amount,Description\n28/12/2026,-10,TEST"
        assertEquals(BillFileImporter.Kind.CSV, BillFileImporter.detect(bytes(text)))
        assertEquals(BillFileImporter.Kind.CSV, BillFileImporter.detect(text.toByteArray(charset("UTF-16"))))
    }

    @Test fun emptyBinaryZipAndOldExcelAreNotCsv() {
        for (data in listOf(byteArrayOf(), bytes("PK archive"), byteArrayOf(0xd0.toByte(), 0xcf.toByte(), 0x11, 0xe0.toByte()), byteArrayOf(0, 1, 2))) {
            assertThrows(IllegalArgumentException::class.java) { BillFileImporter.detect(data) }
        }
    }

    @Test fun wechatIsSelectedAutomatically() {
        val text = "微信支付账单\n交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,备注\n2026-12-28 12:00:00,商户消费,TEST,商品,支出,20,零钱,支付成功,SYNTHETIC-ID,"
        val result = BillFileImporter.parseCsv(bytes(text), "AUD")
        assertEquals("微信账单", result.format)
        assertEquals("CNY", result.entries.single().currency)
    }

    @Test fun alipayIsSelectedAutomatically() {
        val text = "交易时间,交易对方,收/支,金额,交易状态\n2026-12-28 12:00:00,TEST,收入,30,交易成功"
        assertEquals("支付宝账单", BillFileImporter.parseCsv(bytes(text), "AUD").format)
    }

    @Test fun nativeBackupKeepsItsCurrency() {
        val text = "日期,时间,类型,金额,商户,来源,币种\n2026-12-28,12:00:00,支出,20,TEST,手动,USD"
        val result = BillFileImporter.parseCsv(bytes(text), "AUD")
        assertEquals("Bsoul 备份", result.format)
        assertEquals("USD", result.entries.single().currency)
    }

    @Test fun ordinaryBankHeadersStillUseTheirOwnLayout() {
        val text = "Date,Amount,Description,Balance\n28/12/2026,-20,TEST,100"
        val result = BillFileImporter.parseCsv(bytes(text), "AUD")
        assertEquals(BillCsvFormat.BANK.label, result.format)
        assertEquals("expense", result.entries.single().type)
    }

    @Test fun headerlessBankLayoutIsValidatedAndHasLegacyDuplicateKeys() {
        val text = "28/12/2026,-20,TEST,100\n29/12/2026,30,TEST INCOME,130"
        val result = BillFileImporter.parseCsv(bytes(text), "AUD")
        assertEquals("银行四列 CSV", result.format)
        assertEquals(listOf(20.0, 30.0), result.entries.map { it.amount })
        assertTrue(result.warnings.isNotEmpty())
        val legacy = BillCsvParser.parse(text, BillCsvFormat.COMMBANK, "AUD")
        assertEquals(legacy.entries.map { it.key }, result.entries.map { it.alternateKeys.single() })
        assertEquals(result.entries.map { it.key }, BillFileImporter.parseCsv(bytes(text), "AUD").entries.map { it.key })
    }

    @Test fun arbitraryFourColumnsAreNotAutomaticallyAssumedToBeBankTransactions() {
        for (text in listOf(
            "not a date,-20,TEST,100",
            "28/12/2026,not money,TEST,100",
            "28/12/2026,-20,TEST,not a balance",
            "28/12/2026,-20,1234,100"
        )) assertThrows(IllegalArgumentException::class.java) { BillFileImporter.parseCsv(bytes(text), "AUD") }
    }

    @Test fun oneInvalidHeaderlessRowDoesNotTriggerPartialLayoutGuessing() {
        val text = "28/12/2026,-20,TEST,100\n31/02/2026,-20,TEST,80"
        assertThrows(IllegalArgumentException::class.java) { BillFileImporter.parseCsv(bytes(text), "AUD") }
    }
}
