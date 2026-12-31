package dev.m3.tracker

import android.content.Context
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A backup is a zip of the database and the receipt photos. It is not encrypted. */
internal object Backup {
    private const val DATABASE = "ledger.db"
    private const val MEGABYTE = 1024L * 1024
    private const val MAX_ZIP = 1024 * MEGABYTE
    private const val MAX_DATABASE = 200 * MEGABYTE
    private const val MAX_RECEIPT = 25 * MEGABYTE
    private const val MAX_FILES = 20_000
    private const val KEEP = 8
    private const val WEEK = 7 * 86_400_000L
    private val receiptName = Regex("""receipts/[A-Za-z0-9_-]{1,64}""")
    private val fileName = Regex("""m3-backup-(\d{4}-\d{2}-\d{2})(?: \(\d+\))?\.zip""")

    fun name(date: LocalDate): String = "m3-backup-$date.zip"

    fun write(context: Context, ledger: Ledger, output: OutputStream) = inWorkFolder(context) { work ->
        val database = File(work, DATABASE)
        val receipts = ledger.copyDatabase(database)
        ZipOutputStream(output.buffered()).use { zip ->
            fun add(name: String, file: File) {
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            add(DATABASE, database)
            for (id in receipts.distinct()) {
                val file = File(ledger.receiptFiles, id)
                if (receiptName.matches("receipts/$id") && file.isFile) add("receipts/$id", file)
            }
        }
    }

    /** Replaces everything in [ledger] with the backup. Nothing changes unless the whole file checks out. */
    fun restore(context: Context, ledger: Ledger, input: InputStream) = inWorkFolder(context) { work ->
        val archive = File(work, "backup.zip")
        archive.outputStream().use { copy(input, it, MAX_ZIP) }
        val database = File(work, DATABASE)
        val receipts = File(work, "receipts").apply { check(mkdirs()) }
        try {
            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().take(MAX_FILES + 1).toList()
                require(entries.size <= MAX_FILES) { "This backup has too many files." }
                require(entries.map { it.name }.toSet().size == entries.size &&
                    entries.any { it.name == DATABASE } &&
                    entries.all { it.name == DATABASE || receiptName.matches(it.name) }) { "This isn’t an M³ backup." }
                var total = 0L
                for (entry in entries) {
                    val limit = if (entry.name == DATABASE) MAX_DATABASE else MAX_RECEIPT
                    total += zip.getInputStream(entry).use { source ->
                        File(work, entry.name).outputStream().use { copy(source, it, limit) }
                    }
                    require(total <= MAX_ZIP) { "This backup is too large." }
                }
            }
        } catch (e: ZipException) {
            throw IllegalArgumentException("This isn’t an M³ backup, or it is damaged.", e)
        }
        check(context, database)
        ledger.replaceData(database, receipts)
    }

    private fun check(context: Context, database: File) {
        val damaged = "The database in this backup is damaged."
        try {
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE, DatabaseErrorHandler {}).use { db ->
                val version = db.version
                require(version <= Ledger.SCHEMA) { "This backup was made by a newer M³. Update the app first." }
                require(version >= 1) { "This isn’t an M³ backup." }
                db.rawQuery("PRAGMA integrity_check", null).use {
                    require(it.moveToFirst() && it.getString(0) == "ok") { damaged }
                }
                val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use {
                    buildSet { while (it.moveToNext()) add(it.getString(0)) }
                }
                val needed = listOf("entries", "categories") +
                    (if (version >= 2) listOf("accounts", "sms_sources", "kotak_accounts", "receipts") else emptyList()) +
                    (if (version >= 3) listOf("category_options") else emptyList()) +
                    (if (version >= 4) listOf("payee_accounts") else emptyList()) +
                    (if (version >= 6) listOf("balance_checks", "budgets", "recurring") else emptyList())
                require(tables.containsAll(needed)) { "This isn’t an M³ backup." }
            }
            // Upgrading and loading the copy proves the app can read it before anything is replaced.
            Ledger.forDatabase(context, database.absolutePath).use { it.refresh() }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException(damaged, e)
        }
    }

    private fun copy(input: InputStream, output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count == -1) return total
            total += count
            require(total <= limit) { "This backup is too large." }
            output.write(buffer, 0, count)
        }
    }

    private fun <T> inWorkFolder(context: Context, action: (File) -> T): T {
        val work = File(context.noBackupFilesDir, "backup-${UUID.randomUUID()}")
        check(work.mkdirs())
        return try {
            action(work)
        } finally {
            work.deleteRecursively()
        }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("backup", Context.MODE_PRIVATE)

    fun folder(context: Context): Uri? = preferences(context).getString("folder", null)?.let(Uri::parse)

    fun lastBackup(context: Context): Long = preferences(context).getLong("last", 0)

    fun chooseFolder(context: Context, folder: Uri) {
        context.contentResolver.takePersistableUriPermission(
            folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        preferences(context).edit().putString("folder", folder.toString()).apply()
    }

    /** Returns false, writing nothing, when the ledger is empty: it must not replace an earlier good backup. */
    @Synchronized
    fun toFolder(context: Context, ledger: Ledger): Boolean {
        val tree = checkNotNull(folder(context))
        ledger.ensureLoaded()
        val snapshot = ledger.snapshot.value
        if (snapshot.transactions.isEmpty() && snapshot.accounts.isEmpty()) return false
        val resolver = context.contentResolver
        val name = name(LocalDate.now())
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        inWorkFolder(context) { work ->
            val zip = File(work, name)
            zip.outputStream().use { write(context, ledger, it) }
            // Always a new document, so a failed write cannot damage an existing backup.
            val target = checkNotNull(DocumentsContract.createDocument(resolver, parent, "application/zip", name))
            try {
                checkNotNull(resolver.openOutputStream(target, "wt")).use { output ->
                    zip.inputStream().use { it.copyTo(output) }
                }
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                throw e
            }
            preferences(context).edit().putLong("last", System.currentTimeMillis()).apply()
            // The new backup is safe, so failing to tidy up is not a failed backup.
            runCatching { tidy(context, tree, target, name) }
        }
        return true
    }

    private fun tidy(context: Context, tree: Uri, written: Uri, name: String) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val writtenId = DocumentsContract.getDocumentId(written)
        val files = checkNotNull(resolver.query(children, columns, null, null, null)).use {
            buildList { while (it.moveToNext()) add(it.getString(0) to it.getString(1)) }
        }
        val (own, others) = files.partition { it.first == writtenId }
        val delete = outdated(others.map { it.second }, name)
        for ((id, other) in others) if (other in delete) {
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
        // Android adds "(1)" when a file is renamed to the name it already has.
        if (own.any { it.second != name }) runCatching { DocumentsContract.renameDocument(resolver, written, name) }
    }

    /**
     * Which of the other files in the folder to delete after [written] was saved: earlier copies of the same day,
     * then all but the newest ones. Only M³'s own backup names are ever returned.
     */
    fun outdated(others: List<String>, written: String): Set<String> {
        val date = fileName.matchEntire(written)?.groupValues?.get(1) ?: return emptySet()
        val backups = others.mapNotNull { name -> fileName.matchEntire(name)?.let { name to it.groupValues[1] } }
        val sameDay = backups.filter { it.second == date }
        val older = (backups - sameDay.toSet()).sortedByDescending { it.second }.drop(KEEP - 1)
        return (sameDay + older).map { it.first }.toSet()
    }

    fun isDue(last: Long, now: Long): Boolean = now - last >= WEEK || last > now

    fun csv(snapshot: LedgerSnapshot): String {
        val accounts = snapshot.accounts.associate { it.id to it.name }
        val time = DateTimeFormatter.ofPattern("HH:mm")
        fun cell(value: String): String {
            // A spreadsheet runs a cell that starts like a formula, and payee names come from outside.
            val formula = value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') ||
                value.firstOrNull() in listOf('\t', '\r', '\n')
            return "\"" + (if (formula) "'$value" else value).replace("\"", "\"\"") + "\""
        }
        val header = listOf("date", "time", "type", "amount", "payee", "note", "description", "category",
            "subcategory", "account", "to account", "tags", "reference", "refund for")
        val entries = snapshot.transactions.associateBy { it.id }
        val rows = snapshot.transactions.sortedBy { it.details.time }.map { entry ->
            val details = entry.details
            val paid = Instant.ofEpochMilli(details.time).atZone(ZoneId.systemDefault())
            listOf(
                paid.toLocalDate().toString(), time.format(paid), details.direction.label,
                BigDecimal.valueOf(details.paise, 2).toPlainString(), details.party, details.note, details.notes,
                details.category.name, details.category.subcategory, accounts[details.accountId].orEmpty(),
                accounts[details.destinationId].orEmpty(), details.tags.joinToString(", "),
                entry.alerts.mapNotNull { it.reference }.distinct().joinToString(" "),
                entries[entry.refundOf]?.details?.let { "${it.party.ifBlank { it.title }}, ${localDate(it.time)}" }.orEmpty(),
            )
        }
        return "\uFEFF" + (listOf(header) + rows).joinToString("") { row -> row.joinToString(",", postfix = "\r\n", transform = ::cell) }
    }
}

/** Writes the weekly backup if a folder has been chosen. Call when the app opens, off the main thread. */
internal fun backUpIfDue(context: Context, ledger: Ledger) {
    // A failure leaves the last backup date as it was, which the Accounts tab shows.
    runCatching {
        if (Backup.folder(context) != null && Backup.isDue(Backup.lastBackup(context), System.currentTimeMillis())) {
            Backup.toFolder(context, ledger)
        }
    }
}

/** Backup, restore and export controls, shown at the end of the Accounts tab. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupSection(ledger: Ledger, onMessage: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(Backup.folder(context)) }
    var last by remember { mutableStateOf(Backup.lastBackup(context)) }
    var chosen by rememberSaveable { mutableStateOf<Uri?>(null) }

    fun run(failure: String, action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                onMessage(withContext(Dispatchers.IO) { action() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: IllegalArgumentException) {
                onMessage(e.message ?: failure)
            } catch (_: Exception) {
                onMessage(failure)
            } finally {
                busy = false
                last = Backup.lastBackup(context)
            }
        }
    }
    fun backUp() = run("Couldn’t back up. Try choosing the folder again.") {
        if (Backup.toFolder(context, ledger)) "Backup saved." else "Nothing to back up yet."
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            if (runCatching { Backup.chooseFolder(context, uri) }.isSuccess) {
                folder = uri
                backUp()
            } else onMessage("Couldn’t use that folder. Choose another.")
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen = it }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) run("Couldn’t export. Try again.") {
            ledger.ensureLoaded()
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                it.write(Backup.csv(ledger.snapshot.value).toByteArray())
            }
            "CSV exported."
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Backup", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(
            if (last == 0L) "No backup yet. Choose a folder and M³ backs up there every week."
            else "Last backup ${DateFormat.getMediumDateFormat(context).format(Date(last))}",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Backup and CSV files are not encrypted. Anyone who has them can read them.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val target = Modifier.heightIn(min = 48.dp)
            AccentButton("Back up now", { if (folder == null) pickFolder.launch(null) else backUp() }, enabled = !busy)
            OutlinedButton(
                onClick = { pickBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                target, enabled = !busy,
            ) { Text("Restore") }
            OutlinedButton(onClick = { export.launch("m3-export-${LocalDate.now()}.csv") }, target, enabled = !busy) {
                Text("Export CSV")
            }
            if (folder != null) TextButton(onClick = { pickFolder.launch(folder) }, target, enabled = !busy) {
                Text("Change folder")
            }
        }
    }

    chosen?.let { uri ->
        AlertDialog(
            onDismissRequest = { chosen = null },
            title = { Text("Replace what is in M³?") },
            text = {
                Text("Restoring replaces every payment, account and receipt in the app with the ones in the backup. " +
                    "Anything added since that backup is lost.")
            },
            confirmButton = {
                TextButton(onClick = {
                    chosen = null
                    run("Couldn’t restore. Your data is unchanged.") {
                        checkNotNull(context.contentResolver.openInputStream(uri)).use { Backup.restore(context, ledger, it) }
                        RecurringReminder.schedule(context)
                        "Backup restored."
                    }
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = { chosen = null }) { Text("Cancel") } },
        )
    }
}
