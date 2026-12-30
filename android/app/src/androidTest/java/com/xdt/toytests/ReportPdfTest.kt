package com.xdt.toytests

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 仅使用测试进程创建的临时报告，验证系统 PDF 字体、分页和导出文件读取流程。 */
@RunWith(AndroidJUnit4::class)
class ReportPdfTest {
    /** 用法：安卓测试运行器无参执行，生成含长标题及多条异常的报告并逐页回读。无返回值。 */
    @Test
    fun paginatedIssuesOpenInAndroidRenderer() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val file = File.createTempFile("toy-report-", ".pdf", app.cacheDir)
        val question = JSONObject().put("id", "V01").put("lang", "zh").put("cat", "V").put("title", "十四还是四十")
        val rows = List(32) {
            JSONObject().put("q", question).put("score", 3).put("env", JSONObject().put("firmware", "Test"))
                .put("actual", "第 $it 轮，未识别更正".repeat(50)).put("time", "2026-01-01 09:18:00")
        }
        val words = ReportWords(false, emptyMap(), mapOf("V" to "口语理解"))
        val report = ReportData(ReportTask("长标题与换页".repeat(80), rows), words)
        try {
            file.outputStream().use { writeReport(report, ReportFormat.PDF, it) }
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(descriptor).use { renderer ->
                assertTrue(renderer.pageCount >= 3)
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(842, page.height)
                        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            // 页眉色条应出现在每一页固定位置；空白页无法通过本项验证。
                            assertTrue(Color.red(bitmap.getPixel(36, 36)) < 200)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }
}
