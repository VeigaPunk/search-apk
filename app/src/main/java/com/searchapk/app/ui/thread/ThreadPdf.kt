package com.searchapk.app.ui.thread

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.searchapk.app.R
import com.searchapk.app.core.SearchThread
import java.io.OutputStream

private const val PAGE_WIDTH = 595
private const val PAGE_HEIGHT = 842
private const val MARGIN = 48f
private const val FOOTER_BASELINE = 811f
private const val BODY_WIDTH = PAGE_WIDTH - (MARGIN * 2).toInt()
private const val TEXT_BOTTOM = 770f
private const val PARAGRAPH_GAP = 10f
private const val QUESTION_GAP = 18f

/** A4, black-on-white, with the app font and selectable Canvas/StaticLayout text. */
internal fun writeThreadPdf(context: Context, thread: SearchThread, output: OutputStream) {
    require(thread.turns.isNotEmpty()) { "A thread must contain a question to export." }
    val regular = ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular) ?: Typeface.MONOSPACE
    val bold = ResourcesCompat.getFont(context, R.font.jetbrains_mono_semibold) ?: Typeface.DEFAULT_BOLD
    val styles = mapOf(
        ExportStyle.TITLE to PdfTextStyle(bold, 22f, 29f, 12f),
        ExportStyle.QUESTION to PdfTextStyle(bold, 15f, 21f, QUESTION_GAP),
        ExportStyle.HEADING to PdfTextStyle(bold, 15f, 22f, PARAGRAPH_GAP),
        ExportStyle.BODY to PdfTextStyle(regular, 11f, 17f, PARAGRAPH_GAP),
        ExportStyle.NOTE to PdfTextStyle(regular, 11f, 17f, PARAGRAPH_GAP),
        ExportStyle.SOURCE to PdfTextStyle(regular, 11f, 17f, PARAGRAPH_GAP),
    )
    val footerPaint = textPaint(regular, 9f)
    val lines = exportParagraphs(thread).flatMap { it.blocks }.flatMap { block ->
        block.layout(styles.getValue(block.style)).lineBlocks(styles.getValue(block.style).spaceAfter)
    }
    val document = PdfDocument()
    var lineIndex = 0
    var pageNumber = 1
    try {
        while (lineIndex < lines.size) {
            val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create())
            var y = MARGIN
            while (lineIndex < lines.size) {
                val line = lines[lineIndex]
                if (y + line.height > TEXT_BOTTOM) break
                val layout = line.layout
                val canvas = page.canvas
                canvas.save()
                canvas.translate(MARGIN, y - layout.getLineTop(line.line))
                canvas.clipRect(0f, layout.getLineTop(line.line).toFloat(), BODY_WIDTH.toFloat(), layout.getLineBottom(line.line).toFloat())
                layout.draw(canvas)
                canvas.restore()
                y += line.height + line.spaceAfter
                lineIndex++
            }
            val footer = "$pageNumber"
            page.canvas.drawText(footer, PAGE_WIDTH - MARGIN - footerPaint.measureText(footer), FOOTER_BASELINE, footerPaint)
            document.finishPage(page)
            pageNumber++
        }
        document.writeTo(output)
    } finally {
        document.close()
    }
}

private class PdfTextStyle(val typeface: Typeface, val size: Float, val lineHeight: Float, val spaceAfter: Float)
private class PdfLine(val layout: StaticLayout, val line: Int, val height: Float, val spaceAfter: Float)

/** One line independently, so no glyph is split or drawn twice when a page breaks. */
private fun StaticLayout.lineBlocks(spaceAfter: Float): List<PdfLine> = (0 until lineCount).map { line ->
    PdfLine(this, line, getLineBottom(line) - getLineTop(line).toFloat(), if (line == lineCount - 1) spaceAfter else 0f)
}

private fun ExportBlock.layout(style: PdfTextStyle): StaticLayout = StaticLayout.Builder.obtain(
    text, 0, text.length, textPaint(style.typeface, style.size), BODY_WIDTH,
)
    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
    .setLineSpacing(style.lineHeight - style.size, 1f)
    .setIncludePad(false)
    .build()

private fun textPaint(typeface: Typeface, size: Float): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.BLACK
    textSize = size
    this.typeface = typeface
}
