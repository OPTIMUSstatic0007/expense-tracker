package com.aditya.houseledger.csv

/** One parsed CSV record and the 1-based line of the file on which it starts. */
data class CsvRecord(val line: Int, val fields: List<String>)

/** RFC 4180 reader/writer. Written files are Excel-friendly: BOM, CRLF, every field quoted. */
object CsvCodec {
    private const val BOM = '\uFEFF'

    fun write(rows: List<List<String>>): String = buildString {
        append(BOM)
        for (row in rows) {
            row.joinTo(this, ",") { "\"" + it.replace("\"", "\"\"") + "\"" }
            append("\r\n")
        }
    }

    fun read(text: String): List<List<String>> = readRecords(text).map { it.fields }

    /** Tolerates a BOM, LF/CRLF/CR line ends, unquoted fields and newlines inside quotes. */
    fun readRecords(text: String): List<CsvRecord> {
        val src = text.removePrefix(BOM.toString())
        val records = ArrayList<CsvRecord>()
        var fields = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var line = 1
        var recordLine = 1
        var pending = false // something has been read for the current record

        fun endField() { fields.add(field.toString()); field.setLength(0) }
        fun endRecord() {
            endField()
            records.add(CsvRecord(recordLine, fields))
            fields = ArrayList()
            pending = false
        }

        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (!pending) { recordLine = line; pending = true }
            when {
                inQuotes -> when {
                    c == '"' && i + 1 < src.length && src[i + 1] == '"' -> { field.append('"'); i++ }
                    c == '"' -> inQuotes = false
                    else -> { field.append(c); if (c == '\n') line++ }
                }
                c == '"' && field.isEmpty() -> inQuotes = true
                c == ',' -> endField()
                c == '\r' || c == '\n' -> {
                    if (c == '\r' && i + 1 < src.length && src[i + 1] == '\n') i++
                    endRecord()
                    line++
                }
                else -> field.append(c)
            }
            i++
        }
        if (pending) endRecord()
        return records
    }
}
