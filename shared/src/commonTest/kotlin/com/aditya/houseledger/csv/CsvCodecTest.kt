package com.aditya.houseledger.csv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CsvCodecTest {
    @Test
    fun roundTripsHardText() {
        val rows = listOf(
            listOf("He said \"hi\", ok", "line one\nline two", "\u20B9845 \uD83D\uDED2", ""),
            listOf("crlf\r\ninside", "", "", "x"),
        )
        assertEquals(rows, CsvCodec.read(CsvCodec.write(rows)))
    }

    @Test
    fun writeQuotesEveryFieldWithBomAndCrlf() {
        val out = CsvCodec.write(listOf(listOf("a", "b\"c")))
        assertEquals("\uFEFF\"a\",\"b\"\"c\"\r\n", out)
    }

    @Test
    fun readsExcelSavedFile() {
        assertEquals(
            listOf(listOf("a", "b"), listOf("x,1", "2")),
            CsvCodec.read("\uFEFFa,b\r\n\"x,1\",2\r\n"),
        )
    }

    @Test
    fun readsLfFilesWithoutTrailingNewlineAndKeepsEmptyFields() {
        assertEquals(listOf(listOf("a", "", "c"), listOf("", "")), CsvCodec.read("a,,c\n,"))
    }

    @Test
    fun recordsCarryTheirStartingLineEvenAfterQuotedNewlines() {
        val lines = CsvCodec.readRecords("h\n\"a\nb\",1\nlast\n").map { it.line }
        assertEquals(listOf(1, 2, 4), lines)
        assertTrue(CsvCodec.read("").isEmpty())
    }
}
