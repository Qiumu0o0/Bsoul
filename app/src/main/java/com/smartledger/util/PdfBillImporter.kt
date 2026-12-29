package com.smartledger.util

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.coroutineContext

object PdfBillImporter {
    suspend fun previewFromUri(context: Context, uri: Uri, currency: String, year: Int?, password: String): Result<BillCsvPreview> =
        withContext(Dispatchers.IO) {
            try {
                val bytes = ByteArrayOutputStream()
                requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开 PDF 文件" }.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(bytes.size() + n <= BillCsvParser.MAX_BYTES) { "PDF 文件不能超过 20 MB，请拆分后导入" }
                        bytes.write(buffer, 0, n)
                    }
                }
                previewBytes(context, bytes.toByteArray(), currency, year, password)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }

    suspend fun previewBytes(context: Context, data: ByteArray, currency: String, year: Int?, password: String): Result<BillCsvPreview> =
        withContext(Dispatchers.IO) {
            try {
                require(data.size <= BillCsvParser.MAX_BYTES) { "PDF 文件不能超过 20 MB，请拆分后导入" }
                require(data.take(5).toByteArray().contentEquals("%PDF-".toByteArray())) { "请选择有效的 PDF 文件" }
                PDFBoxResourceLoader.init(context.applicationContext)
                PDDocument.load(data, password).use { document ->
                    require(document.numberOfPages in 1..100) { "PDF 最多支持 100 页，请拆分后导入" }
                    require(document.currentAccessPermission.canExtractContent()) { "此 PDF 不允许提取文字，请使用银行提供的可导出版本" }
                    val pages = mutableListOf<List<PdfBillLine>>()
                    var count = 0
                    for (page in 1..document.numberOfPages) {
                        coroutineContext.ensureActive()
                        val glyphs = mutableListOf<PdfBillGlyph>()
                        val stripper = object : PDFTextStripper() {
                            override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                                require(glyphs.size + textPositions.size <= 100_000) { "第 $page 页文字过多，请拆分文件" }
                                textPositions.forEach { position ->
                                    glyphs += PdfBillGlyph(position.unicode, position.xDirAdj, position.yDirAdj, position.widthDirAdj)
                                }
                            }
                        }
                        stripper.sortByPosition = true
                        stripper.startPage = page
                        stripper.endPage = page
                        stripper.getText(document)
                        count += glyphs.size
                        require(count <= 1_000_000) { "PDF 文字过多，请拆分文件" }
                        require(glyphs.any { it.text.isNotBlank() }) { "第 $page 页没有可提取文字，扫描或图片 PDF 暂不支持，请使用 CSV 或文字版 PDF" }
                        pages += BillPdfTableParser.lines(glyphs)
                    }
                    Result.success(BillPdfTableParser.parse(pages, currency, year))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: InvalidPasswordException) { Result.failure(IllegalArgumentException("PDF 密码为空或不正确，请在导入前填写文件密码")) }
            catch (e: Exception) { Result.failure(IllegalArgumentException(e.message ?: "无法读取 PDF，请检查文件是否损坏")) }
        }
}
