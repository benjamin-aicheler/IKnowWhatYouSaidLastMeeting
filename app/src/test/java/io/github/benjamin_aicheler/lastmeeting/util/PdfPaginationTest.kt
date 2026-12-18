// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPaginationTest {

    @Test
    fun paginateLineHeightsSplitsLongHeaderAcrossPages() {
        // A4 usable height: pageBottomY (802) - pageTopY (40) = 762pt.
        // 40 lines x 24pt = 960pt -> 31 lines (744pt) on page 1, 9 lines (216pt) on page 2.
        val lineHeights = List(40) { 24f }
        val (slices, finalY) = PdfExporter.paginateLineHeights(
            lineHeights = lineHeights,
            currentY = 40f,
            pageTopY = 40f,
            pageBottomY = 802f
        )

        assertEquals(2, slices.size)
        assertEquals(PaginatedLineSlice(startLine = 0, endLine = 30, startsOnNewPage = false, height = 744f), slices[0])
        assertEquals(PaginatedLineSlice(startLine = 31, endLine = 39, startsOnNewPage = true, height = 216f), slices[1])
        assertEquals(40f + 216f, finalY, 0.001f)
    }

    @Test
    fun paginateLineHeightsRespectsExactPageBoundaryAndNonTopContinuation() {
        // Remaining space on page 1 is 802 - 762 = 40pt (two 20pt lines fit exactly).
        val (slices, finalY) = PdfExporter.paginateLineHeights(
            lineHeights = listOf(20f, 20f, 16f),
            currentY = 762f,
            pageTopY = 40f,
            pageBottomY = 802f
        )

        assertEquals(2, slices.size)
        assertEquals(PaginatedLineSlice(startLine = 0, endLine = 1, startsOnNewPage = false, height = 40f), slices[0])
        assertEquals(PaginatedLineSlice(startLine = 2, endLine = 2, startsOnNewPage = true, height = 16f), slices[1])
        assertEquals(56f, finalY, 0.001f)
    }

    @Test
    fun paginateLineHeightsMakesProgressOnOversizedSingleLineWithoutEmptyPageLoop() {
        val (slices, finalY) = PdfExporter.paginateLineHeights(
            lineHeights = listOf(900f, 20f),
            currentY = 40f,
            pageTopY = 40f,
            pageBottomY = 802f
        )

        assertEquals(2, slices.size)
        // Fresh page (y == pageTopY) draws the oversized line immediately rather than emitting a blank page.
        assertFalse(slices[0].startsOnNewPage)
        assertEquals(0, slices[0].startLine)
        assertEquals(0, slices[0].endLine)
        // Following line overflows past pageBottomY and moves cleanly to a new page.
        assertTrue(slices[1].startsOnNewPage)
        assertEquals(1, slices[1].startLine)
        assertEquals(60f, finalY, 0.001f)
    }

    @Test
    fun paginateLineHeightsHandlesEmptyListWithoutAdvancingY() {
        val (slices, finalY) = PdfExporter.paginateLineHeights(
            lineHeights = emptyList(),
            currentY = 128f,
            pageTopY = 40f,
            pageBottomY = 802f
        )

        assertTrue(slices.isEmpty())
        assertEquals(128f, finalY, 0.001f)
    }

    @Test
    fun paginateLinesAccountsForTopAndBottomOverhangAtPageBoundaries() {
        // Remaining space on page 1: 802 - 762 = 40pt.
        // Line 0 (20pt) fits, line 1 (20pt + 6pt bottom overhang = 26pt) exceeds 40pt and moves to page 2.
        val lines = listOf(
            LineMetrics(height = 20f, topOverhang = 0f, bottomOverhang = 0f),
            LineMetrics(height = 20f, topOverhang = 4f, bottomOverhang = 6f),
            LineMetrics(height = 20f, topOverhang = 0f, bottomOverhang = 0f)
        )
        val (slices, finalY) = PdfExporter.paginateLines(
            lines = lines,
            currentY = 762f,
            pageTopY = 40f,
            pageBottomY = 802f
        )

        assertEquals(2, slices.size)
        assertEquals(PaginatedLineSlice(startLine = 0, endLine = 0, startsOnNewPage = false, height = 20f), slices[0])
        // On page 2, slice starts at line 1 (4pt top overhang) and ends at line 2 (0pt bottom overhang): 4 + 20 + 20 = 44pt.
        assertEquals(PaginatedLineSlice(startLine = 1, endLine = 2, startsOnNewPage = true, height = 44f), slices[1])
        assertEquals(84f, finalY, 0.001f)
    }
}
