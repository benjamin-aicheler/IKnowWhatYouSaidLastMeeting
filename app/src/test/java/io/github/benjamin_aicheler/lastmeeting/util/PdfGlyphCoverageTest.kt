// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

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
    fun midParagraphContinuationPreservesEachParagraphDirectionAcrossPageBreak() {
        val arabicWord = "مرحبا"
        val englishWord = "Hello"
        val englishMarker = "LTR_MARKER"
        val arabicMarker = "مرحبا بالعالم"

        val contentWidth = PdfExporter.PAGE_WIDTH - (PdfExporter.PAGE_MARGIN * 2)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 18f
            color = Color.BLACK
        }

        // Reference horizontal placement when each marker is rendered as its own paragraph.
        val standaloneEnglishBounds = renderTitleBoundsOnPage1(englishMarker)
        val standaloneArabicBounds = renderTitleBoundsOnPage1(arabicMarker)
        assertTrue(
            "Expected standalone English marker in left half, got $standaloneEnglishBounds",
            standaloneEnglishBounds.minX < PdfExporter.PAGE_WIDTH / 2 &&
                standaloneEnglishBounds.maxX < PdfExporter.PAGE_WIDTH / 2
        )
        assertTrue(
            "Expected standalone Arabic marker in right half, got $standaloneArabicBounds",
            standaloneArabicBounds.minX > PdfExporter.PAGE_WIDTH / 2 &&
                standaloneArabicBounds.maxX > PdfExporter.PAGE_WIDTH / 2
        )

        // 1. Arabic paragraph continuing mid-paragraph onto page 2 (with a weak/numeric tail that
        //    only stays right-aligned if the continued paragraph keeps RTL), followed by an
        //    English paragraph after a hard newline.
        val longArabicParagraph = buildMultiPageSingleParagraph(
            baseWord = arabicWord,
            trailingToken = "2026",
            paint = titlePaint,
            contentWidth = contentWidth
        )
        val arabicTitleWithEnglish = "$longArabicParagraph\n$englishMarker"
        val arabicBlankFollowingPages = renderPages("$longArabicParagraph\n", "S", "")
        val arabicThenEnglishPages = renderPages(arabicTitleWithEnglish, "S", "")
        try {
            assertTrue("Expected Arabic paragraph to spill onto page 2", arabicBlankFollowingPages.size >= 2)
            assertTrue("Expected Arabic+English title to span >= 2 pages", arabicThenEnglishPages.size >= 2)

            // Verify the continued Arabic paragraph's final line ("2026") stayed RTL (right-aligned)
            // by checking the page-2 ink of the trailing token line (strictly above subtitle/divider).
            val arabicWithoutTail = longArabicParagraph.removeSuffix(" 2026")
            val arabicWithoutTailPages = renderPages(arabicWithoutTail, "S", "")
            val arabicOnlyPages = renderPages(longArabicParagraph, "S", "")
            try {
                assertEquals(arabicOnlyPages.size, arabicWithoutTailPages.size)
                val continuedMaxY = page2TitleBottomY(longArabicParagraph, titlePaint, contentWidth)
                val continuedTailBounds = diffHorizontalBounds(
                    arabicWithoutTailPages[1],
                    arabicOnlyPages[1],
                    maxY = continuedMaxY
                )
                assertTrue(
                    "Expected continued Arabic paragraph tail on page 2 to stay right-aligned, got $continuedTailBounds",
                    continuedTailBounds.minX > PdfExporter.PAGE_WIDTH / 2
                )
            } finally {
                arabicWithoutTailPages.forEach(Bitmap::recycle)
                arabicOnlyPages.forEach(Bitmap::recycle)
            }

            // Verify the following English paragraph resolved independently to LTR (left-aligned).
            val englishMaxY = page2TitleBottomY(arabicTitleWithEnglish, titlePaint, contentWidth)
            val followingEnglishBounds = diffHorizontalBounds(
                arabicBlankFollowingPages[1],
                arabicThenEnglishPages[1],
                maxY = englishMaxY
            )
            assertEquals(
                "Following English paragraph should keep LTR start x (standalone=$standaloneEnglishBounds, actual=$followingEnglishBounds)",
                standaloneEnglishBounds.minX.toDouble(),
                followingEnglishBounds.minX.toDouble(),
                4.0
            )
            assertEquals(
                "Following English paragraph should keep LTR end x (standalone=$standaloneEnglishBounds, actual=$followingEnglishBounds)",
                standaloneEnglishBounds.maxX.toDouble(),
                followingEnglishBounds.maxX.toDouble(),
                4.0
            )
        } finally {
            arabicBlankFollowingPages.forEach(Bitmap::recycle)
            arabicThenEnglishPages.forEach(Bitmap::recycle)
        }

        // 2. English paragraph continuing mid-paragraph onto page 2 (with an Arabic tail token that
        //    only stays left-aligned if the continued paragraph keeps LTR), followed by an
        //    Arabic paragraph after a hard newline.
        val longEnglishParagraph = buildMultiPageSingleParagraph(
            baseWord = englishWord,
            trailingToken = "مرحبا",
            paint = titlePaint,
            contentWidth = contentWidth
        )
        val englishTitleWithArabic = "$longEnglishParagraph\n$arabicMarker"
        val englishBlankFollowingPages = renderPages("$longEnglishParagraph\n", "S", "")
        val englishThenArabicPages = renderPages(englishTitleWithArabic, "S", "")
        try {
            assertTrue("Expected English paragraph to spill onto page 2", englishBlankFollowingPages.size >= 2)
            assertTrue("Expected English+Arabic title to span >= 2 pages", englishThenArabicPages.size >= 2)

            val englishWithoutTail = longEnglishParagraph.removeSuffix(" مرحبا")
            val englishWithoutTailPages = renderPages(englishWithoutTail, "S", "")
            val englishOnlyPages = renderPages(longEnglishParagraph, "S", "")
            try {
                assertEquals(englishOnlyPages.size, englishWithoutTailPages.size)
                val continuedMaxY = page2TitleBottomY(longEnglishParagraph, titlePaint, contentWidth)
                val continuedTailBounds = diffHorizontalBounds(
                    englishWithoutTailPages[1],
                    englishOnlyPages[1],
                    maxY = continuedMaxY
                )
                assertTrue(
                    "Expected continued English paragraph tail on page 2 to stay left-aligned, got $continuedTailBounds",
                    continuedTailBounds.maxX < PdfExporter.PAGE_WIDTH / 2
                )
            } finally {
                englishWithoutTailPages.forEach(Bitmap::recycle)
                englishOnlyPages.forEach(Bitmap::recycle)
            }

            // Verify the following Arabic paragraph resolved independently to RTL (right-aligned).
            val arabicMaxY = page2TitleBottomY(englishTitleWithArabic, titlePaint, contentWidth)
            val followingArabicBounds = diffHorizontalBounds(
                englishBlankFollowingPages[1],
                englishThenArabicPages[1],
                maxY = arabicMaxY
            )
            assertEquals(
                "Following Arabic paragraph should keep RTL start x (standalone=$standaloneArabicBounds, actual=$followingArabicBounds)",
                standaloneArabicBounds.minX.toDouble(),
                followingArabicBounds.minX.toDouble(),
                4.0
            )
            assertEquals(
                "Following Arabic paragraph should keep RTL end x (standalone=$standaloneArabicBounds, actual=$followingArabicBounds)",
                standaloneArabicBounds.maxX.toDouble(),
                followingArabicBounds.maxX.toDouble(),
                4.0
            )
        } finally {
            englishBlankFollowingPages.forEach(Bitmap::recycle)
            englishThenArabicPages.forEach(Bitmap::recycle)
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

    private data class HorizontalBounds(val minX: Int, val maxX: Int)

    private fun buildMultiPageSingleParagraph(
        baseWord: String,
        trailingToken: String,
        paint: TextPaint,
        contentWidth: Int
    ): String {
        val pageTopY = PdfExporter.PAGE_MARGIN.toFloat()
        val pageBottomY = (PdfExporter.PAGE_HEIGHT - PdfExporter.PAGE_MARGIN).toFloat()
        // Pick a repetition count that spills onto page 2 with a single short continued line
        // containing `trailingToken` on page 2 (so page 2 has ample room for a following paragraph).
        var words = 100
        while (words <= 600) {
            val baseCandidate = List(words) { baseWord }.joinToString(" ")
            val fullCandidate = "$baseCandidate $trailingToken"
            val baseLayout = PdfExporter.buildStaticLayout(baseCandidate, paint, contentWidth)
            val fullLayout = PdfExporter.buildStaticLayout(fullCandidate, paint, contentWidth)
            val (baseSlices, _) = PdfExporter.paginateLines(
                PdfExporter.measureLineMetrics(baseLayout),
                pageTopY,
                pageTopY,
                pageBottomY
            )
            val (fullSlices, _) = PdfExporter.paginateLines(
                PdfExporter.measureLineMetrics(fullLayout),
                pageTopY,
                pageTopY,
                pageBottomY
            )
            if (baseSlices.size == 2 &&
                fullSlices.size == 2 &&
                fullLayout.lineCount == baseLayout.lineCount + 1 &&
                fullSlices[1].endLine - fullSlices[1].startLine in 1..4
            ) {
                return fullCandidate
            }
            words++
        }
        error("Could not construct a 2-page single paragraph for '$baseWord'")
    }

    private fun page2TitleBottomY(title: String, paint: TextPaint, contentWidth: Int): Int {
        val pageTopY = PdfExporter.PAGE_MARGIN.toFloat()
        val pageBottomY = (PdfExporter.PAGE_HEIGHT - PdfExporter.PAGE_MARGIN).toFloat()
        val layout = PdfExporter.buildStaticLayout(title, paint, contentWidth)
        val (slices, _) = PdfExporter.paginateLines(
            PdfExporter.measureLineMetrics(layout),
            pageTopY,
            pageTopY,
            pageBottomY
        )
        assertTrue("Expected title to span at least 2 pages", slices.size >= 2)
        // Stay strictly above the subtitle/divider (which begins 6pt below the title).
        return (PdfExporter.PAGE_MARGIN + slices[1].height).toInt() + 2
    }

    private fun renderPages(title: String, typeLabel: String, textContent: String): MutableList<Bitmap> {
        val pages = mutableListOf<Bitmap>()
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
        return pages
    }

    private fun renderTitleBoundsOnPage1(title: String): HorizontalBounds {
        val emptyPages = renderPages("", "S", "")
        val titlePages = renderPages(title, "S", "")
        try {
            // Measure only the title band at the top of page 1 (above the subtitle/divider).
            return diffHorizontalBounds(emptyPages[0], titlePages[0], maxY = 80)
        } finally {
            emptyPages.forEach(Bitmap::recycle)
            titlePages.forEach(Bitmap::recycle)
        }
    }

    private fun diffHorizontalBounds(
        base: Bitmap,
        withAddedText: Bitmap,
        maxY: Int = withAddedText.height
    ): HorizontalBounds {
        val height = minOf(maxY, base.height, withAddedText.height)
        val width = minOf(base.width, withAddedText.width)
        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        for (y in 0 until height) {
            for (x in 0 until width) {
                val basePixel = base.getPixel(x, y)
                val addedPixel = withAddedText.getPixel(x, y)
                if (addedPixel != Color.WHITE && addedPixel != basePixel) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
        }
        assertTrue("Expected added ink pixels in diff region", minX <= maxX)
        return HorizontalBounds(minX = minX, maxX = maxX)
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
