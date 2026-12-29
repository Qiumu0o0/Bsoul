package com.smartledger.util

import android.app.Application
import android.net.Uri
import androidx.room.Room
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.Transaction
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PdfBillImporterTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase

    @Before fun resources() {
        PDFBoxResourceLoader.init(context)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, database)
    }

    @After fun closeDatabase() {
        database.close()
        AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
    }

    private fun pdf(password: String? = null, blank: Boolean = false, allowExtraction: Boolean = true): File {
        val output = File(context.cacheDir, "synthetic-bank.pdf")
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            if (!blank) PDPageContentStream(document, page).use { stream ->
                fun text(x: Float, y: Float, text: String) {
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 10f)
                    stream.newLineAtOffset(x, y)
                    stream.showText(text)
                    stream.endText()
                }
                text(30f, 750f, "SYNTHETIC STATEMENT - NO REAL ACCOUNT DATA")
                listOf(30f to "Date", 140f to "Description", 350f to "Debit", 430f to "Credit", 510f to "Balance").forEach { (x, value) -> text(x, 700f, value) }
                listOf(30f to "28/12/2026", 140f to "TEST SHOP", 330f to "20.00", 510f to "1000.00").forEach { (x, value) -> text(x, 680f, value) }
                listOf(30f to "29/12/2026", 140f to "TEST INCOME", 430f to "30.00", 510f to "1030.00").forEach { (x, value) -> text(x, 660f, value) }
            }
            val permission = AccessPermission().apply { setCanExtractContent(allowExtraction) }
            if (password != null) document.protect(StandardProtectionPolicy("synthetic-owner", password, permission).apply { encryptionKeyLength = 128 })
            document.save(output)
        }
        return output
    }

    @Test fun realPdfExtractionPreservesEmptyColumnsAndDoesNotWriteBeforeConfirmation(): Unit = runBlocking {
        val result = PdfBillImporter.previewFromUri(context, Uri.fromFile(pdf()), "AUD", null, "").getOrThrow()
        assertEquals(listOf(20.0, 30.0), result.entries.map { it.amount })
        assertEquals(listOf("expense", "income"), result.entries.map { it.type })
        assertEquals(0, result.invalid)
        assertFalse(context.getDatabasePath("smart_ledger.db").exists())
        val dao = AppDatabase.getInstance(context).transactionDao()
        assertEquals(0, dao.getCount())
        val imported = CsvImporter.importPreview(context, result)
        assertNull(imported.error)
        assertEquals(2, imported.added)
        val repeated = CsvImporter.importPreview(context, result)
        assertEquals(0, repeated.added)
        assertEquals(2, repeated.duplicates)
        assertEquals(2, dao.getCount())
        assertEquals(20.0, dao.getTotalExpenseSum("AUD").first(), 0.001)
        assertEquals(0.0, dao.getTotalExpenseSum("CNY").first(), 0.001)
        // Preserve a synthetic fixture for visual inspection outside the test runner.
        File("build/pdf-fixtures").mkdirs()
        pdf().copyTo(File("build/pdf-fixtures/synthetic-bank.pdf"), overwrite = true)
    }

    @Test fun passwordProtectedPdfRequiresCorrectPassword() = runBlocking {
        val uri = Uri.fromFile(pdf(password = "synthetic-user"))
        assertTrue(PdfBillImporter.previewFromUri(context, uri, "AUD", null, "wrong").isFailure)
        assertEquals(2, PdfBillImporter.previewFromUri(context, uri, "AUD", null, "synthetic-user").getOrThrow().entries.size)
    }

    @Test fun pagesWithoutTextHaveClearFailure() = runBlocking {
        val result = PdfBillImporter.previewFromUri(context, Uri.fromFile(pdf(blank = true)), "AUD", null, "")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("没有可提取文字"))
    }

    @Test fun extractionPermissionsAreRespected() = runBlocking {
        val uri = Uri.fromFile(pdf(password = "synthetic-user", allowExtraction = false))
        val result = PdfBillImporter.previewFromUri(context, uri, "AUD", null, "synthetic-user")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("不允许提取文字"))
    }

    @Test fun unifiedImporterRecognizesPdfWithCsvFilename() = runBlocking {
        val mislabeled = pdf().copyTo(File(context.cacheDir, "statement.csv"), overwrite = true)
        val result = BillFileImporter.previewFromUri(context, Uri.fromFile(mislabeled), "AUD").getOrThrow()
        assertEquals("PDF 银行账单", result.format)
        assertEquals(2, result.entries.size)
        assertFalse(context.getDatabasePath("smart_ledger.db").exists())
    }

    @Test fun unifiedImporterRecognizesCsvWithPdfFilenameAndIgnoresPdfOptions() = runBlocking {
        val file = File(context.cacheDir, "statement.pdf")
        file.writeText("Date,Amount,Description\n28/12/2026,-20,TEST", Charsets.UTF_8)
        val result = BillFileImporter.previewFromUri(context, Uri.fromFile(file), "AUD", "bad year", "unused").getOrThrow()
        assertEquals(BillCsvFormat.BANK.label, result.format)
        assertEquals(20.0, result.entries.single().amount, 0.001)
    }

    @Test fun automaticHeaderlessImportsRecognizePreviouslyManualCommBankImports() = runBlocking {
        val text = "28/12/2026,-20,TEST,100"
        val manual = BillCsvParser.parse(text, BillCsvFormat.COMMBANK, "AUD")
        assertEquals(1, CsvImporter.importPreview(context, manual).added)
        val auto = BillFileImporter.parseCsv(text.toByteArray(), "AUD")
        val report = CsvImporter.importPreview(context, auto)
        assertNull(report.error)
        assertEquals(0, report.added)
        assertEquals(1, report.duplicates)
        assertEquals(1, AppDatabase.getInstance(context).transactionDao().getCount())
    }

    @Test fun unifiedImporterPassesPdfPasswordAndValidatesPdfYear() = runBlocking {
        val uri = Uri.fromFile(pdf(password = "synthetic-user"))
        assertTrue(BillFileImporter.previewFromUri(context, uri, "AUD", "bad year").isFailure)
        assertTrue(BillFileImporter.previewFromUri(context, uri, "AUD", password = "wrong").isFailure)
        assertEquals(2, BillFileImporter.previewFromUri(context, uri, "AUD", password = "synthetic-user").getOrThrow().entries.size)
    }

    @Test fun anzThreePagePdfUsesCommencingYearAudAndCreditDebitOrder(): Unit = runBlocking {
        val file = File(context.cacheDir, "synthetic-anz.pdf")
        PDDocument().use { document ->
            for (number in 1..3) {
                val page = PDPage()
                document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    fun text(x: Float, y: Float, value: String) {
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 10f)
                        stream.newLineAtOffset(x, y)
                        stream.showText(value)
                        stream.endText()
                    }
                    text(30f, 760f, "SYNTHETIC FIXTURE - NO PERSONAL DATA")
                    text(30f, 740f, "ANZ Plus Everyday")
                    text(30f, 720f, "Transaction List")
                    text(30f, 700f, "Commencing 5 December 2026")
                    listOf(30f to "Date", 140f to "Description", 350f to "Credit", 430f to "Debit", 510f to "Balance")
                        .forEach { (x, value) -> text(x, 670f, value) }
                    listOf(30f to "28 Dec", 140f to "SYNTHETIC SHOP", 430f to "\$20.00", 510f to "\$100.00")
                        .forEach { (x, value) -> text(x, 650f, value) }
                    text(140f, 638f, "SYNTHETIC CITY $number")
                    listOf(30f to "29 Dec", 140f to "SYNTHETIC INCOME", 330f to "\$30.00", 510f to "\$130.00")
                        .forEach { (x, value) -> text(x, 620f, value) }
                }
            }
            document.save(file)
        }
        val preview = BillFileImporter.previewFromUri(context, Uri.fromFile(file), "CNY").getOrThrow()
        assertEquals(6, preview.entries.size)
        assertEquals(0, preview.invalid)
        assertTrue(preview.entries.all { it.currency == "AUD" })
        assertEquals(3, preview.entries.count { it.type == "expense" })
        assertTrue(preview.entries.filter { it.type == "expense" }.all { it.merchant!!.contains("SYNTHETIC CITY") })
        assertEquals(0, database.transactionDao().getCount())
        val report = CsvImporter.importPreview(context, preview)
        assertNull(report.error)
        assertEquals(setOf("AUD"), report.currencies)
        assertEquals(60.0, database.transactionDao().getTotalExpenseSum("AUD").first(), 0.001)
        assertEquals(90.0, database.transactionDao().getTotalIncomeSum("AUD").first(), 0.001)
        assertEquals(0.0, database.transactionDao().getTotalExpenseSum("CNY").first(), 0.001)
        File("build/pdf-fixtures").mkdirs()
        file.copyTo(File("build/pdf-fixtures/synthetic-anz.pdf"), overwrite = true)
    }

    @Test fun allConflictingTransactionsReturnFailureWithoutAddingRecords() = runBlocking {
        val preview = BillFileImporter.parseCsv("Date,Amount,Description\n28/12/2026,-20,TEST".toByteArray(), "AUD")
        val entry = preview.entries.single()
        database.transactionDao().insert(Transaction(amount = 99.0, type = entry.type, currency = entry.currency,
            source = "csv", notificationKey = entry.key, transactionTime = entry.time))
        val report = CsvImporter.importPreview(context, preview)
        assertNotNull(report.error)
        assertEquals(0, report.added)
        assertEquals(1, report.invalid)
        assertEquals(1, database.transactionDao().getCount())
    }
}
