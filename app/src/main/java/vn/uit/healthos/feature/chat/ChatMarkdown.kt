package vn.uit.healthos.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A chat reply is text with tables in between; [Table.rows] always have as many cells as the header. */
internal sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

private val tableDelimiter = Regex("""^\s*\|?(\s*:?-+:?\s*\|)+(\s*:?-+:?\s*)?$""")
private val cellSeparator = Regex("""(?<!\\)\|""")
private val lineBreakTag = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)

/** A table starts at a line with cells followed by a `|---|---|` line of the same width, and ends with its last row. */
internal fun splitMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    val text = mutableListOf<String>()

    fun flushText() {
        val paragraph = text.dropWhile(String::isBlank).dropLastWhile(String::isBlank).joinToString("\n")
        if (paragraph.isNotEmpty()) blocks += MarkdownBlock.Paragraph(paragraph)
        text.clear()
    }

    var i = 0
    while (i < lines.size) {
        val header = tableHeader(lines[i], lines.getOrNull(i + 1))
        if (header == null) {
            text += lines[i++]
            continue
        }
        flushText()
        i += 2
        val rows = mutableListOf<List<String>>()
        while (i < lines.size && '|' in lines[i]) {
            val cells = tableCells(lines[i++])
            rows += List(header.size) { cells.getOrElse(it) { "" } }
        }
        blocks += MarkdownBlock.Table(header, rows)
    }
    flushText()
    return blocks
}

private fun tableHeader(line: String, next: String?): List<String>? {
    if (next == null || '|' !in line || !tableDelimiter.matches(next)) return null
    return tableCells(line).takeIf { it.size == tableCells(next).size }
}

private fun tableCells(line: String): List<String> {
    val cells = line.trim().split(cellSeparator).toMutableList()
    if (cells.size > 1 && cells.first().isBlank()) cells.removeAt(0)
    if (cells.size > 1 && cells.last().isBlank()) cells.removeAt(cells.lastIndex)
    return cells.map { it.replace("\\|", "|").replace(lineBreakTag, "\n").trim() }
}

/** The reply as it should be read aloud: no markup, and table rows as plain phrases. */
internal fun speakableText(raw: String): String = splitMarkdownBlocks(raw).joinToString("\n") { block ->
    when (block) {
        is MarkdownBlock.Paragraph -> block.text
        is MarkdownBlock.Table -> (listOf(block.header) + block.rows).joinToString("\n") { row ->
            row.filter(String::isNotBlank).joinToString(", ") + "."
        }
    }
}.replace("*", "").replace("#", "").trim()

/** Up to this many columns share the bubble's width; wider tables scroll sideways. */
private const val MAX_FITTED_COLUMNS = 3
private val ScrolledColumnWidth = 120.dp
private val TableShape = RoundedCornerShape(10.dp)

@Composable
internal fun MarkdownTable(table: MarkdownBlock.Table, modifier: Modifier = Modifier) {
    val line = LocalContentColor.current.copy(alpha = 0.24f)
    val headerFill = LocalContentColor.current.copy(alpha = 0.08f)
    val fitted = table.header.size <= MAX_FITTED_COLUMNS
    val weights = remember(table) {
        table.header.indices.map { column ->
            (table.rows.map { it[column] } + table.header[column]).maxOf(String::length).coerceIn(8, 24).toFloat()
        }
    }
    val widthModifier = if (fitted) {
        Modifier.fillMaxWidth()
    } else {
        Modifier.horizontalScroll(rememberScrollState()).width(ScrolledColumnWidth * table.header.size)
    }
    Column(modifier = modifier.clip(TableShape).border(1.dp, line, TableShape).then(widthModifier)) {
        TableRow(table.header, weights, FontWeight.SemiBold, headerFill)
        table.rows.forEach { row ->
            HorizontalDivider(color = line)
            TableRow(row, weights, FontWeight.Normal, Color.Transparent)
        }
    }
}

/** One stop for a screen reader, so a row is read together. */
@Composable
private fun TableRow(cells: List<String>, weights: List<Float>, fontWeight: FontWeight, fill: Color) {
    Row(modifier = Modifier.fillMaxWidth().background(fill).semantics(mergeDescendants = true) {}) {
        cells.forEachIndexed { column, cell ->
            Text(
                text = remember(cell) { renderSimpleMarkdown(cell) },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = fontWeight,
                modifier = Modifier.weight(weights[column]).padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}
