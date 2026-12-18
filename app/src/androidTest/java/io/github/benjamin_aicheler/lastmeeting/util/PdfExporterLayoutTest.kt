// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfExporterLayoutTest {

    @Test
    fun buildStaticLayoutPreservesSurrogatePairsCombiningMarksAndBidiAcrossWrappedLines() {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
        val narrowWidth = 110
        val inputs = listOf(
            "abc" + "😀".repeat(60) + "xyz",
            "e\u0301".repeat(80),
            "Meeting مرحبا 2026 ".repeat(15),
            "https://example.com/" + "segment/".repeat(35) + "😀😀"
        )

        for (input in inputs) {
            val layout = PdfExporter.buildStaticLayout(input, paint, narrowWidth)
            assertTrue("Expected multi-line wrapping for input length ${input.length}", layout.lineCount >= 2)

            val reconstructed = StringBuilder()
            for (lineIndex in 0 until layout.lineCount) {
                val start = layout.getLineStart(lineIndex)
                val end = layout.getLineEnd(lineIndex)
                val lineSlice = input.substring(start, end)
                if (lineSlice.isNotEmpty()) {
                    assertFalse(
                        "Line $lineIndex ended on orphaned high surrogate",
                        Character.isHighSurrogate(lineSlice.last())
                    )
                    assertFalse(
                        "Line $lineIndex started on orphaned low surrogate",
                        Character.isLowSurrogate(lineSlice.first())
                    )
                }
                reconstructed.append(lineSlice)
            }
            assertEquals(input, reconstructed.toString())
        }
    }

    @Test
    fun longMultiPageHeaderAndBlankParagraphBodyRenderAcrossMultiplePages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val longTitle = (1..55).joinToString(separator = "\n") { idx ->
            "Multi-Page Header Line $idx — Team Review 😀"
        }
        val body = "Opening paragraph.\n\nSecond paragraph after blank line.\n" +
            (1..25).joinToString(separator = "\n") { "Action item #$it" }

        var outputFile: File? = null
        try {
            outputFile = PdfExporter.exportToCachePdf(
                context = context,
                title = longTitle,
                typeLabel = "Transcript",
                textContent = body
            ).getOrThrow()

            ParcelFileDescriptor.open(outputFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertTrue("Expected >= 2 PDF pages, got ${renderer.pageCount}", renderer.pageCount >= 2)
                    for (pageIndex in 0 until 2) {
                        renderer.openPage(pageIndex).use { page ->
                            val bitmap = Bitmap.createBitmap(
                                page.width,
                                page.height,
                                Bitmap.Config.ARGB_8888
                            )
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val pixels = IntArray(bitmap.width * bitmap.height)
                                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                                assertTrue(
                                    "Expected non-blank rendered content on page $pageIndex",
                                    pixels.any { it != Color.WHITE }
                                )
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
            }
        } finally {
            outputFile?.delete()
        }
    }

    @Test
    fun exportedPdfPreservesFallbackScriptAndStackedMarkInkAtPageBoundaries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tibetan = "བོད་སྐད་ཀྱི་ཡིག་གཟུགས་ཀྱི་ཚད་གཞི་བརྟག་དཔྱད། \u0F40\u0FB2\u0F71\u0F74\u0F80"
        val stacked = "A\u0301\u0302\u0308\u030A\u030B\u030C g\u0323\u0324\u0325\u0326\u0327\u0328"
        val contentWidth = PdfExporter.PAGE_WIDTH - (PdfExporter.PAGE_MARGIN * 2)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 18f
            color = Color.BLACK
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 11f
            color = Color.BLACK
        }

        val referenceTitleInk = countUnclippedLayoutInk(tibetan, titlePaint, contentWidth)
        val referenceBodyInk = countUnclippedLayoutInk(stacked, bodyPaint, contentWidth)
        assertTrue(referenceTitleInk > 0)
        assertTrue(referenceBodyInk > 0)

        val filler = (1..44).joinToString("\n") { "Filler line $it" }
        val baseInk = renderExportedPdfInk(context, "", "S", "$filler\n\nNext page marker")
        val sampleInk = renderExportedPdfInk(context, tibetan, "S", "$filler\n$stacked\nNext page marker")
        val renderedSampleInk = sampleInk - baseInk
        val expectedMin = ((referenceTitleInk + referenceBodyInk) * 0.90).toInt()
        assertTrue(
            "Expected exported PDF ink ($renderedSampleInk) to preserve fallback and stacked mark coverage (ref=${referenceTitleInk + referenceBodyInk})",
            renderedSampleInk >= expectedMin
        )
    }

    private fun renderExportedPdfInk(
        context: android.content.Context,
        title: String,
        typeLabel: String,
        body: String
    ): Int {
        var outputFile: File? = null
        try {
            outputFile = PdfExporter.exportToCachePdf(context, title, typeLabel, body).getOrThrow()
            var totalInk = 0
            ParcelFileDescriptor.open(outputFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for (pageIndex in 0 until renderer.pageCount) {
                        renderer.openPage(pageIndex).use { page ->
                            val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                totalInk += countInkPixels(bitmap)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
            }
            return totalInk
        } finally {
            outputFile?.delete()
        }
    }

    private fun countUnclippedLayoutInk(text: String, paint: TextPaint, width: Int): Int {
        val layout = PdfExporter.buildStaticLayout(text, paint, width)
        val pad = 80
        val bitmap = Bitmap.createBitmap(width + pad * 2, layout.height + pad * 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas = Canvas(bitmap)
            canvas.translate(pad.toFloat(), pad.toFloat())
            layout.draw(canvas)
            return countInkPixels(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun countInkPixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var count = 0
        for (pixel in pixels) {
            if (pixel != Color.WHITE) count++
        }
        return count
    }
}
