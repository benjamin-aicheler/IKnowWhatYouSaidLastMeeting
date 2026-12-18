// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import io.github.benjamin_aicheler.lastmeeting.R
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

internal data class LineMetrics(
    val height: Float,
    val topOverhang: Float = 0f,
    val bottomOverhang: Float = 0f
)

internal data class PaginatedLineSlice(
    val startLine: Int,
    val endLine: Int,
    val startsOnNewPage: Boolean,
    val height: Float
)

object PdfExporter {

    internal const val SHARED_PDF_DIR_NAME = "shared_pdfs"
    internal const val SHARED_PDF_RETENTION_MS = 24L * 60L * 60L * 1000L

    fun exportToPdf(
        context: Context,
        title: String,
        typeLabel: String,
        textContent: String
    ): Result<String> {
        return DownloadsExporter.export(context, ExportFileNames.pdf(title, typeLabel), "application/pdf") { stream ->
            writePdfDocument(title, typeLabel, textContent, stream)
        }
    }

    fun exportToCachePdf(
        context: Context,
        title: String,
        typeLabel: String,
        textContent: String
    ): Result<File> {
        return try {
            pruneExpiredSharedPdfs(context.cacheDir)
            val outFile = writeCachePdf(context.cacheDir, title, typeLabel) { stream ->
                writePdfDocument(title, typeLabel, textContent, stream)
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun writeCachePdf(
        cacheDir: File,
        title: String,
        typeLabel: String,
        writeDocument: (OutputStream) -> Unit
    ): File {
        val sharedDir = File(cacheDir, SHARED_PDF_DIR_NAME)
        if (!sharedDir.exists() && !sharedDir.mkdirs() && !sharedDir.isDirectory) {
            throw IOException("Could not create shared PDF directory: ${sharedDir.absolutePath}")
        }
        val prefix = ExportFileNames.pdf(title, typeLabel).removeSuffix(".pdf") + "_"
        // Reserve a new path for every share: existing URI grants must keep their contents.
        val outFile = File.createTempFile(prefix, ".pdf", sharedDir)
        try {
            FileOutputStream(outFile).use(writeDocument)
            return outFile
        } catch (e: Exception) {
            outFile.delete()
            throw e
        }
    }

    internal fun pruneExpiredSharedPdfs(
        cacheDir: File,
        nowMillis: Long = System.currentTimeMillis(),
        maxAgeMillis: Long = SHARED_PDF_RETENTION_MS
    ): Int {
        val sharedDir = File(cacheDir, SHARED_PDF_DIR_NAME)
        if (!sharedDir.isDirectory) return 0
        val cutoffMillis = nowMillis - maxAgeMillis
        var deletedCount = 0
        sharedDir.listFiles().orEmpty().forEach { file ->
            if (file.isFile && file.lastModified() < cutoffMillis && file.delete()) {
                deletedCount++
            }
        }
        return deletedCount
    }

    fun exportAudioToDownloads(
        context: Context,
        title: String,
        audioFile: File
    ): Result<String> {
        if (!audioFile.exists()) {
            return Result.failure(Exception(context.getString(R.string.msg_audio_not_found)))
        }
        return DownloadsExporter.export(context, ExportFileNames.audio(title), "audio/mp4") { out ->
            audioFile.inputStream().use { input ->
                input.copyTo(out)
            }
        }
    }

    internal fun paginateLineHeights(
        lineHeights: List<Float>,
        currentY: Float,
        pageTopY: Float,
        pageBottomY: Float
    ): Pair<List<PaginatedLineSlice>, Float> = paginateLines(
        lines = lineHeights.map { LineMetrics(height = it) },
        currentY = currentY,
        pageTopY = pageTopY,
        pageBottomY = pageBottomY
    )

    internal fun paginateLines(
        lines: List<LineMetrics>,
        currentY: Float,
        pageTopY: Float,
        pageBottomY: Float
    ): Pair<List<PaginatedLineSlice>, Float> {
        if (lines.isEmpty()) {
            return emptyList<PaginatedLineSlice>() to currentY
        }

        val slices = mutableListOf<PaginatedLineSlice>()
        var y = currentY
        var lineIndex = 0
        while (lineIndex < lines.size) {
            val firstLineTotalHeight =
                lines[lineIndex].topOverhang + lines[lineIndex].height + lines[lineIndex].bottomOverhang
            val startsOnNewPage = y > pageTopY && y + firstLineTotalHeight > pageBottomY
            if (startsOnNewPage) {
                y = pageTopY
            }

            val startLine = lineIndex
            var endLine = lineIndex
            val sliceTopOverhang = lines[startLine].topOverhang
            var nominalSliceHeight = lines[startLine].height
            while (endLine + 1 < lines.size) {
                val nextLine = endLine + 1
                val candidateTotalHeight =
                    sliceTopOverhang + nominalSliceHeight + lines[nextLine].height + lines[nextLine].bottomOverhang
                if (y + candidateTotalHeight <= pageBottomY) {
                    endLine = nextLine
                    nominalSliceHeight += lines[nextLine].height
                } else {
                    break
                }
            }

            val sliceTotalHeight = sliceTopOverhang + nominalSliceHeight + lines[endLine].bottomOverhang
            slices += PaginatedLineSlice(
                startLine = startLine,
                endLine = endLine,
                startsOnNewPage = startsOnNewPage,
                height = sliceTotalHeight
            )
            y += sliceTotalHeight
            lineIndex = endLine + 1
        }
        return slices to y
    }

    internal fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        textDirection: TextDirectionHeuristic = TextDirectionHeuristics.FIRSTSTRONG_LTR
    ): StaticLayout {
        val builder = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(textDirection)
            .setLineSpacing(2f, 1.15f)
            .setIncludePad(true)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setBreakStrategy(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    LineBreaker.BREAK_STRATEGY_SIMPLE
                } else {
                    Layout.BREAK_STRATEGY_SIMPLE
                }
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUseLineSpacingFromFallbacks(true)
        }
        return builder.build()
    }

    internal fun measureLineMetrics(layout: StaticLayout): List<LineMetrics> {
        val text = layout.text.toString()
        val paint = layout.paint
        val bounds = Rect()
        return (0 until layout.lineCount).map { i ->
            val lineTop = layout.getLineTop(i)
            val lineBottom = layout.getLineBottom(i)
            val nominalHeight = (lineBottom - lineTop).toFloat()
            val lineStart = layout.getLineStart(i)
            val lineEnd = trimTrailingLineBreak(text, lineStart, layout.getLineEnd(i))
            var topOverhang = 0f
            var bottomOverhang = 0f
            if (lineEnd > lineStart) {
                paint.getTextBounds(text, lineStart, lineEnd, bounds)
                val baseline = layout.getLineBaseline(i)
                val inkTop = baseline + bounds.top
                val inkBottom = baseline + bounds.bottom
                val rawTopOverhang = (lineTop - inkTop).toFloat()
                val rawBottomOverhang = (inkBottom - lineBottom).toFloat()
                // Add 1pt safety pad for antialiasing fringes when glyphs extend past nominal bounds.
                if (rawTopOverhang > 0f) {
                    topOverhang = rawTopOverhang + 1f
                }
                if (rawBottomOverhang > 0f) {
                    bottomOverhang = rawBottomOverhang + 1f
                }
            }
            LineMetrics(
                height = nominalHeight,
                topOverhang = topOverhang,
                bottomOverhang = bottomOverhang
            )
        }
    }

    private fun trimTrailingLineBreak(text: CharSequence, start: Int, end: Int): Int {
        var trimmed = end
        while (trimmed > start && (text[trimmed - 1] == '\n' || text[trimmed - 1] == '\r')) {
            trimmed--
        }
        return trimmed
    }

    private fun extractSliceText(layout: StaticLayout, startLine: Int, endLine: Int): CharSequence {
        val startChar = layout.getLineStart(startLine)
        var endChar = layout.getLineEnd(endLine)
        // Strip a trailing hard newline on non-final slices so the slice layout does not gain an extra blank line.
        if (endLine < layout.lineCount - 1 && endChar > startChar && layout.text[endChar - 1] == '\n') {
            endChar--
        }
        return layout.text.subSequence(startChar, endChar)
    }

    private fun startsMidParagraph(layout: StaticLayout, startLine: Int): Boolean {
        if (startLine <= 0) return false
        val startChar = layout.getLineStart(startLine)
        return startChar > 0 && layout.text[startChar - 1] != '\n'
    }

    private fun findContinuedParagraphEndLine(layout: StaticLayout, startLine: Int, endLine: Int): Int {
        for (line in startLine..endLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line)
            if (lineEnd > lineStart && layout.text[lineEnd - 1] == '\n') {
                return line
            }
        }
        return endLine
    }

    private fun continuedParagraphDirection(layout: StaticLayout, startLine: Int): TextDirectionHeuristic {
        return if (layout.getParagraphDirection(startLine) == Layout.DIR_RIGHT_TO_LEFT) {
            TextDirectionHeuristics.RTL
        } else {
            TextDirectionHeuristics.LTR
        }
    }

    internal const val PAGE_WIDTH = 595 // A4 width in points (72 dpi)
    internal const val PAGE_HEIGHT = 842 // A4 height in points
    internal const val PAGE_MARGIN = 40

    internal fun writePdfDocument(
        title: String,
        typeLabel: String,
        textContent: String,
        outputStream: OutputStream
    ) {
        val pdfDocument = PdfDocument()
        try {
            var currentPage: PdfDocument.Page? = null
            renderDocumentToCanvases(
                title = title,
                typeLabel = typeLabel,
                textContent = textContent,
                startPage = { pageWidth, pageHeight, pageNumber ->
                    val page = pdfDocument.startPage(
                        PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    )
                    currentPage = page
                    page.canvas
                },
                finishPage = {
                    currentPage?.let(pdfDocument::finishPage)
                    currentPage = null
                }
            )
            pdfDocument.writeTo(outputStream)
        } finally {
            pdfDocument.close()
        }
    }

    internal fun renderDocumentToCanvases(
        title: String,
        typeLabel: String,
        textContent: String,
        startPage: (pageWidth: Int, pageHeight: Int, pageNumber: Int) -> Canvas,
        finishPage: () -> Unit = {}
    ) {
        val pageWidth = PAGE_WIDTH
        val pageHeight = PAGE_HEIGHT
        val margin = PAGE_MARGIN
        val contentWidth = pageWidth - (margin * 2)
        val pageTopY = margin.toFloat()
        val pageBottomY = (pageHeight - margin).toFloat()

        var pageNumber = 1
        var canvas = startPage(pageWidth, pageHeight, pageNumber)
        var currentY = pageTopY

        fun startNextPage() {
            finishPage()
            pageNumber++
            canvas = startPage(pageWidth, pageHeight, pageNumber)
            currentY = pageTopY
        }

        fun drawPaginatedLayout(layout: StaticLayout) {
            val metrics = measureLineMetrics(layout)
            val (slices, _) = paginateLines(metrics, currentY, pageTopY, pageBottomY)
            for (slice in slices) {
                if (slice.startsOnNewPage) {
                    startNextPage()
                }
                val isWholeLayout = slice.startLine == 0 && slice.endLine == layout.lineCount - 1
                if (isWholeLayout) {
                    val topOverhang = metrics.firstOrNull()?.topOverhang ?: 0f
                    val bottomOverhang = metrics.lastOrNull()?.bottomOverhang ?: 0f
                    canvas.save()
                    canvas.translate(margin.toFloat(), currentY + topOverhang)
                    layout.draw(canvas)
                    canvas.restore()
                    currentY += topOverhang + layout.height.toFloat() + bottomOverhang
                    continue
                }

                // Render the exact page slice without clipping to nominal line bounds so fallback
                // glyphs and stacked combining marks keep their overhang while adjacent-page lines
                // are excluded from the slice layout altogether.
                val midParagraph = startsMidParagraph(layout, slice.startLine)
                val continuedEndLine = if (midParagraph) {
                    findContinuedParagraphEndLine(layout, slice.startLine, slice.endLine)
                } else {
                    slice.endLine
                }

                if (midParagraph && continuedEndLine < slice.endLine) {
                    // Preserve the continued paragraph's direction without forcing it onto
                    // subsequent hard-newline paragraphs on the same page.
                    val continuedLayout = buildStaticLayout(
                        text = extractSliceText(layout, slice.startLine, continuedEndLine),
                        paint = layout.paint,
                        width = layout.width,
                        textDirection = continuedParagraphDirection(layout, slice.startLine)
                    )
                    val remainderLayout = buildStaticLayout(
                        text = extractSliceText(layout, continuedEndLine + 1, slice.endLine),
                        paint = layout.paint,
                        width = layout.width,
                        textDirection = TextDirectionHeuristics.FIRSTSTRONG_LTR
                    )
                    val topOverhang = measureLineMetrics(continuedLayout).firstOrNull()?.topOverhang ?: 0f
                    val bottomOverhang = measureLineMetrics(remainderLayout).lastOrNull()?.bottomOverhang ?: 0f
                    val remainderOffsetY = maxOf(
                        continuedLayout.height.toFloat(),
                        (layout.getLineTop(continuedEndLine + 1) - layout.getLineTop(slice.startLine)).toFloat()
                    )
                    canvas.save()
                    canvas.translate(margin.toFloat(), currentY + topOverhang)
                    continuedLayout.draw(canvas)
                    canvas.translate(0f, remainderOffsetY)
                    remainderLayout.draw(canvas)
                    canvas.restore()
                    currentY += topOverhang + remainderOffsetY + remainderLayout.height.toFloat() + bottomOverhang
                } else {
                    val direction = if (midParagraph) {
                        continuedParagraphDirection(layout, slice.startLine)
                    } else {
                        TextDirectionHeuristics.FIRSTSTRONG_LTR
                    }
                    val drawableLayout = buildStaticLayout(
                        text = extractSliceText(layout, slice.startLine, slice.endLine),
                        paint = layout.paint,
                        width = layout.width,
                        textDirection = direction
                    )
                    val drawableMetrics = measureLineMetrics(drawableLayout)
                    val topOverhang = drawableMetrics.firstOrNull()?.topOverhang ?: 0f
                    val bottomOverhang = drawableMetrics.lastOrNull()?.bottomOverhang ?: 0f
                    canvas.save()
                    canvas.translate(margin.toFloat(), currentY + topOverhang)
                    drawableLayout.draw(canvas)
                    canvas.restore()
                    currentY += topOverhang + drawableLayout.height.toFloat() + bottomOverhang
                }
            }
        }

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 18f
            color = Color.BLACK
        }

        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
            textSize = 12f
            color = Color.DKGRAY
        }

        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 11f
            color = Color.BLACK
        }

        val linePaint = Paint().apply {
            color = Color.LTGRAY
            strokeWidth = 1f
        }

        // Title (paginated across pages when long)
        drawPaginatedLayout(buildStaticLayout(title, titlePaint, contentWidth))
        currentY += 6f

        // Reserve subtitle + divider together so the divider stays attached to the subtitle.
        val subtitleLayout = buildStaticLayout(typeLabel, subtitlePaint, contentWidth)
        val subtitleMetrics = measureLineMetrics(subtitleLayout)
        val subtitleTopOverhang = subtitleMetrics.firstOrNull()?.topOverhang ?: 0f
        val subtitleBottomOverhang = subtitleMetrics.lastOrNull()?.bottomOverhang ?: 0f
        val subtitleDividerGap = 8f
        val dividerThickness = 1f
        val afterDividerGap = 14f
        val subtitleBlockHeight = subtitleTopOverhang +
            subtitleLayout.height.toFloat() +
            subtitleBottomOverhang +
            subtitleDividerGap +
            dividerThickness
        if (currentY > pageTopY &&
            currentY + subtitleBlockHeight > pageBottomY &&
            subtitleBlockHeight <= (pageBottomY - pageTopY)
        ) {
            startNextPage()
        }

        drawPaginatedLayout(subtitleLayout)
        currentY += subtitleDividerGap
        if (currentY > pageTopY && currentY + dividerThickness > pageBottomY) {
            startNextPage()
        }
        canvas.drawLine(
            margin.toFloat(),
            currentY,
            (pageWidth - margin).toFloat(),
            currentY,
            linePaint
        )
        currentY += afterDividerGap

        // Body paragraphs (preserving blank lines and pagination)
        val paragraphs = textContent
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split("\n")
        for (paragraph in paragraphs) {
            drawPaginatedLayout(buildStaticLayout(paragraph, bodyPaint, contentWidth))
        }

        finishPage()
    }
}
