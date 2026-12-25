package vn.uit.healthos.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import vn.uit.healthos.feature.chat.MarkdownBlock.Paragraph
import vn.uit.healthos.feature.chat.MarkdownBlock.Table

class ChatMarkdownTest {

    private val waterReply = """
        Bạn cần khoảng **8–10 cốc**.

        | Mức uống | Số cốc 250 ml |
        |---|:---:|
        | Tối thiểu | 8 cốc (~2 lít) |
        | Trung bình | **10 cốc** |

        Uống rải đều trong ngày.
    """.trimIndent()

    @Test
    fun `a table is separated from the text around it`() {
        assertEquals(
            listOf(
                Paragraph("Bạn cần khoảng **8–10 cốc**."),
                Table(
                    header = listOf("Mức uống", "Số cốc 250 ml"),
                    rows = listOf(listOf("Tối thiểu", "8 cốc (~2 lít)"), listOf("Trung bình", "**10 cốc**")),
                ),
                Paragraph("Uống rải đều trong ngày."),
            ),
            splitMarkdownBlocks(waterReply),
        )
    }

    @Test
    fun `outer pipes are optional and rows are fitted to the header`() {
        val table = splitMarkdownBlocks("Giờ | Việc\n--- | ---\n7:00\\|7:30 | Đi bộ<br>nhẹ | thừa\n9:00 |").single()

        assertEquals(
            Table(listOf("Giờ", "Việc"), listOf(listOf("7:00|7:30", "Đi bộ\nnhẹ"), listOf("9:00", ""))),
            table,
        )
    }

    @Test
    fun `an empty first cell keeps its column`() {
        val table = splitMarkdownBlocks("| | Sáng | Tối |\n|---|---|---|\n| | 1 viên | |").single()

        assertEquals(Table(listOf("", "Sáng", "Tối"), listOf(listOf("", "1 viên", ""))), table)
    }

    @Test
    fun `pipes and rules in ordinary text do not make a table`() {
        val text = "Huyết áp 120|80 là bình thường.\n---\nĐo lại sau 5 phút.\n| chưa xong"

        assertEquals(listOf(Paragraph(text)), splitMarkdownBlocks(text))
    }

    @Test
    fun `reading aloud skips the table markup`() {
        assertEquals(
            "Bạn cần khoảng 8–10 cốc.\nMức uống, Số cốc 250 ml.\nTối thiểu, 8 cốc (~2 lít).\nTrung bình, 10 cốc.\n" +
                "Uống rải đều trong ngày.",
            speakableText(waterReply),
        )
    }
}
