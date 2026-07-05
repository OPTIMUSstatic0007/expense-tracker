package com.example.expensetracker.bridge

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import com.example.expensetracker.local.TransactionEntity

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Ported from backend ExportService (com.household.ledger.service.ExportService).
 * Converts TransactionEntity list → CSV string or XLSX byte array,
 * using the identical columns, layout and formatting as the backend.
 */
class ExportHelper(private val context: Context) {

    // ── Data class matching backend Transaction shape for export ──

    private data class ExportRow(
        val date: String,
        val entryType: String,
        val amount: BigDecimal,
        val category: String,
        val expenseType: String,
        val paidTo: String,
        val notes: String,
        val balanceAfter: BigDecimal
    )

    // ── Public API ──

    fun exportCsv(entities: List<TransactionEntity>, month: String?, year: String?) {
        val rows = toExportRows(entities)
        val csv = generateCsv(rows, month, year)
        val file = writeToCache("ledger_${month ?: "all"}_${year ?: "all"}.csv", csv.toByteArray())
        shareFile(file, "text/csv")
    }



    // ── Entity → ExportRow mapping (with running balance) ──

    private fun toExportRows(entities: List<TransactionEntity>): List<ExportRow> {
        // Compute running balance oldest-first, same as AndroidBridge.getTransactions()
        val oldestFirst = entities.sortedBy { it.createdAt }
        var balance = BigDecimal.ZERO
        return oldestFirst.map { e ->
            balance = if (e.type == "Credit") balance.add(BigDecimal.valueOf(e.amount))
                      else balance.subtract(BigDecimal.valueOf(e.amount))

            var expenseType = ""
            var paidTo = ""
            var notes = ""
            try {
                val noteObj = JSONObject(e.note)
                expenseType = noteObj.optString("expenseType", "")
                paidTo = noteObj.optString("paidTo", "")
                notes = noteObj.optString("notes", "")
            } catch (_: Exception) {
                notes = e.note
            }

            ExportRow(
                date = formatDate(e.createdAt),
                entryType = e.type,
                amount = BigDecimal.valueOf(e.amount),
                category = e.category,
                expenseType = expenseType,
                paidTo = paidTo,
                notes = notes,
                balanceAfter = balance
            )
        }
    }

    // ── CSV generation (ported from ExportService.generateCsv) ──

    private fun generateCsv(transactions: List<ExportRow>, month: String?, year: String?): String {
        val sb = StringBuilder()
        val exportDate = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(System.currentTimeMillis())

        sb.append("Household Ledger Export\n")
        sb.append("Export Date, $exportDate\n")
        val monthStr = if (month.isNullOrEmpty()) "All" else month
        val yearStr = if (year.isNullOrEmpty()) "All" else year
        sb.append("Period, $monthStr / $yearStr\n\n")

        val totalCredit = transactions.filter { it.entryType == "Credit" }
            .fold(BigDecimal.ZERO) { acc, t -> acc.add(t.amount) }
        val totalDebit = transactions.filter { it.entryType == "Debit" }
            .fold(BigDecimal.ZERO) { acc, t -> acc.add(t.amount) }
        val balance = if (transactions.isNotEmpty()) transactions.last().balanceAfter else BigDecimal.ZERO

        sb.append("Total Cash Added, ${totalCredit.toPlainString()}\n")
        sb.append("Total Expenses, ${totalDebit.toPlainString()}\n")
        sb.append("Remaining Balance, ${balance.toPlainString()}\n\n")

        sb.append("Date,Entry Type,Category,Expense Type,Paid To,Notes,Debit,Credit,Balance\n")

        transactions.forEach { t ->
            val debit = if (t.entryType == "Debit") t.amount.toPlainString() else "0.00"
            val credit = if (t.entryType == "Credit") t.amount.toPlainString() else "0.00"
            val balanceAfter = t.balanceAfter.toPlainString()

            sb.append("\"${t.date}\",")
            sb.append("\"${t.entryType}\",")
            sb.append("\"${t.category}\",")
            sb.append("\"${t.expenseType}\",")
            sb.append("\"${t.paidTo}\",")
            sb.append("\"${t.notes.replace("\"", "\"\"")}\",")
            sb.append("$debit,")
            sb.append("$credit,")
            sb.append("$balanceAfter\n")
        }

        return sb.toString()
    }



    // ── Helpers ──

    private fun formatDate(timestamp: Long): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(timestamp)
    }

    private fun writeToCache(fileName: String, data: ByteArray): File {
        val dir = File(context.cacheDir, "exports")
        dir.mkdirs()
        val file = File(dir, fileName)
        file.writeBytes(data)
        return file
    }

    private fun shareFile(file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Export").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
