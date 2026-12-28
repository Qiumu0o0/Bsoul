package com.smartledger.util

import android.app.Application
import android.net.Uri
import com.smartledger.data.db.AppDatabase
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

    @Before fun resources() { PDFBoxResourceLoader.init(context) }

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
}
