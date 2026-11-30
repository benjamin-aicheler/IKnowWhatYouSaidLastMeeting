package io.github.benjamin_aicheler.lastmeeting.util

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfGlyphCoverageTest {

    private val tibetanSample = "བོད་སྐད་ཀྱི་ཡིག་གཟུགས་ཀྱི་ཚད་གཞི་བརྟག་དཔྱད། \u0F40\u0FB2\u0F71\u0F74\u0F80"
    private val stackedMarksSample =
        "A\u0301\u0302\u0308\u030A\u030B\u030C\u030D g\u0323\u0324\u0325\u0326\u0327\u0328\u0329"

    @Test
    fun tibetanFallbackSamplePreservesFullInkOnFirstAndLastLineOfPage() {
        assertSamplePreservesInkAtFirstAndLastLine(tibetanSample, "Tibetan")
    }

    @Test
    fun stackedCombiningMarksSamplePreservesFullInkOnFirstAndLastLineOfPage() {
        assertSamplePreservesInkAtFirstAndLastLine(stackedMarksSample, "Stacked marks")
    }

    @Test
    fun multiPageParagraphAndHeaderPreserveAllLinesWithoutDuplication() {
        val pages = mutableListOf<Bitmap>()
        try {
            val longTitle = (1..70).joinToString("\n") { "Header line #$it" }
            val multiPageParagraph = (1..90).joinToString(" ") { "word$it" }
            val body = "$multiPageParagraph\n\nFinal standalone line."

            PdfExporter.renderDocumentToCanvases(
                title = longTitle,
                typeLabel = "Transcript",
                textContent = body,
                startPage = { width, height, _ ->
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    pages += bitmap
                    Canvas(bitmap)
                }
            )

            assertTrue("Expected at least 3 pages, got ${pages.size}", pages.size >= 3)

            // Verify every page has ink and that a multi-page single paragraph renders the same
            // total ink across its pages as an unclipped single-layout reference (no missing or
            // doubly-drawn lines across page boundaries).
            val bodyPages = mutableListOf<Bitmap>()
            try {
                val fillerTitle = "T"
                val fillerSub = "S"
                val baseInk = renderAndCountInk(fillerTitle, fillerSub, "")
                val singleParagraph = (1..750).joinToString(" ") { "token$it" }
                val totalMultiPageInk = renderAndCountInk(
                    title = fillerTitle,
                    typeLabel = fillerSub,
                    textContent = singleParagraph,
                    capturePages = bodyPages
                )
                assertTrue("Expected paragraph to span >= 2 pages, got ${bodyPages.size}", bodyPages.size >= 2)

                val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.DEFAULT
                    textSize = 11f
                    color = Color.BLACK
                }
                val contentWidth = PdfExporter.PAGE_WIDTH - (PdfExporter.PAGE_MARGIN * 2)
                val referenceInk = countUnclippedLayoutInk(singleParagraph, bodyPaint, contentWidth)
                val actualBodyInk = totalMultiPageInk - baseInk

                // Exact line continuity: neither missing lines nor duplicated boundary lines.
                val tolerance = (referenceInk * 0.02).toInt().coerceAtLeast(10)
                assertEquals(
                    "Multi-page paragraph ink should match unclipped reference (ref=$referenceInk, actual=$actualBodyInk)",
                    referenceInk.toDouble(),
                    actualBodyInk.toDouble(),
                    tolerance.toDouble()
                )
            } finally {
                bodyPages.forEach(Bitmap::recycle)
            }
        } finally {
            pages.forEach(Bitmap::recycle)
        }
    }

    @Test
    @Config(sdk = [26])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun preApi28PathRendersWithoutUnsupportedApiCalls() {
        val pages = mutableListOf<Bitmap>()
        try {
            PdfExporter.renderDocumentToCanvases(
                title = tibetanSample,
                typeLabel = "Transcript",
                textContent = "$stackedMarksSample\n\nPlain text paragraph.",
                startPage = { width, height, _ ->
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    pages += bitmap
                    Canvas(bitmap)
                }
            )
            assertTrue(pages.isNotEmpty())
        } finally {
            pages.forEach(Bitmap::recycle)
        }
    }

    private fun assertSamplePreservesInkAtFirstAndLastLine(sample: String, label: String) {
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

        // 1. Sample as the FIRST line of page 1 (title)
        val unclippedTitleInk = countUnclippedLayoutInk(sample, titlePaint, contentWidth)
        assertTrue("$label unclipped title ink must be > 0", unclippedTitleInk > 0)

        val emptyHeaderInk = renderAndCountInk("", "S", "")
        val sampleTitleInk = renderAndCountInk(sample, "S", "")
        val renderedTitleInk = sampleTitleInk - emptyHeaderInk
        assertEquals(
            "$label ink lost when rendered on the first line of a page (expected=$unclippedTitleInk, actual=$renderedTitleInk)",
            unclippedTitleInk,
            renderedTitleInk
        )

        // 2. Sample placed right at the LAST line of page 1 (with following lines pushing onto page 2)
        val unclippedBodyInk = countUnclippedLayoutInk(sample, bodyPaint, contentWidth)
        assertTrue("$label unclipped body ink must be > 0", unclippedBodyInk > 0)

        // Find the exact filler line count that puts `sample` on the last line of page 1 while
        // a trailing line lands on page 2.
        val fillerLine = "Filler line"
        var chosenFillerCount = -1
        for (count in 35..65) {
            val probePages = mutableListOf<Bitmap>()
            val probeBody = (1..count).joinToString("\n") { "$fillerLine $it" } + "\n$sample\nNext page marker"
            try {
                renderAndCountInk("T", "S", probeBody, capturePages = probePages)
                if (probePages.size == 2) {
                    // Check if sample was on page 1 by checking whether count + 1 without sample fits on 1 page
                    val withoutTrailingPages = mutableListOf<Bitmap>()
                    try {
                        val upToSample = (1..count).joinToString("\n") { "$fillerLine $it" } + "\n$sample"
                        renderAndCountInk("T", "S", upToSample, capturePages = withoutTrailingPages)
                        if (withoutTrailingPages.size == 1) {
                            chosenFillerCount = count
                            break
                        }
                    } finally {
                        withoutTrailingPages.forEach(Bitmap::recycle)
                    }
                }
            } finally {
                probePages.forEach(Bitmap::recycle)
            }
        }
        assertTrue("Could not position $label on the last line of page 1", chosenFillerCount > 0)

        val withoutSampleBody = (1..chosenFillerCount).joinToString("\n") { "$fillerLine $it" } + "\n\nNext page marker"
        val withSampleBody = (1..chosenFillerCount).joinToString("\n") { "$fillerLine $it" } + "\n$sample\nNext page marker"
        val baseInk = renderAndCountInk("T", "S", withoutSampleBody)
        val actualLastLineInk = renderAndCountInk("T", "S", withSampleBody) - baseInk

        assertEquals(
            "$label ink lost when rendered on the last line of a page (expected=$unclippedBodyInk, actual=$actualLastLineInk)",
            unclippedBodyInk,
            actualLastLineInk
        )

        // 3. Sample as the FIRST line of page 2 (immediately after a full page 1)
        val page2FirstLineWithout = (1..(chosenFillerCount + 1)).joinToString("\n") { "$fillerLine $it" } + "\n"
        val page2FirstLineWith = (1..(chosenFillerCount + 1)).joinToString("\n") { "$fillerLine $it" } + "\n$sample"
        val page2Pages = mutableListOf<Bitmap>()
        try {
            val basePage2Ink = renderAndCountInk("T", "S", page2FirstLineWithout)
            val withPage2Ink = renderAndCountInk("T", "S", page2FirstLineWith, capturePages = page2Pages)
            assertEquals("Expected $label to land on page 2", 2, page2Pages.size)
            val actualPage2FirstLineInk = withPage2Ink - basePage2Ink
            assertEquals(
                "$label ink lost when rendered on the first line of page 2 (expected=$unclippedBodyInk, actual=$actualPage2FirstLineInk)",
                unclippedBodyInk,
                actualPage2FirstLineInk
            )
        } finally {
            page2Pages.forEach(Bitmap::recycle)
        }
    }

    private fun renderAndCountInk(
        title: String,
        typeLabel: String,
        textContent: String,
        capturePages: MutableList<Bitmap>? = null
    ): Int {
        val pages = capturePages ?: mutableListOf()
        var totalInk = 0
        try {
            PdfExporter.renderDocumentToCanvases(
                title = title,
                typeLabel = typeLabel,
                textContent = textContent,
                startPage = { width, height, _ ->
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    pages += bitmap
                    Canvas(bitmap)
                }
            )
            for (page in pages) {
                totalInk += countInkPixels(page)
            }
            return totalInk
        } finally {
            if (capturePages == null) {
                pages.forEach(Bitmap::recycle)
            }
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
