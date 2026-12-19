package com.freefile.tools.viewer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// =====================================================================================
// F74 数据库编辑器：SQLite 副本读写 + 表浏览 + SQL 执行
// =====================================================================================

private const val DB_PAGE_SIZE = 50

private object DbToolkit {

    fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    fun listTables(db: SQLiteDatabase): List<String> {
        val tables = ArrayList<String>()
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) tables.add(cursor.getString(0) ?: continue)
        }
        return tables
    }

    fun loadRows(
        db: SQLiteDatabase,
        table: String,
        offset: Int,
        limit: Int = DB_PAGE_SIZE
    ): Pair<List<String>, List<List<String>>> {
        db.rawQuery(
            "SELECT * FROM ${quote(table)} LIMIT $limit OFFSET $offset",
            null
        ).use { cursor ->
            val columns = cursor.columnNames.toList()
            val rows = ArrayList<List<String>>()
            while (cursor.moveToNext()) {
                rows.add(columns.indices.map { index ->
                    val value = runCatching { cursor.getString(index) }.getOrNull() ?: "NULL"
                    if (value.length > 80) value.substring(0, 80) + "…" else value.replace('\n', ' ')
                })
            }
            return columns to rows
        }
    }

    fun countRows(db: SQLiteDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM ${quote(table)}", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    fun queryText(db: SQLiteDatabase, sql: String): String {
        db.rawQuery(sql, null).use { cursor ->
            val columns = cursor.columnNames.toList()
            val builder = StringBuilder(columns.joinToString(" | "))
            builder.append('\n').append("-".repeat(40)).append('\n')
            var count = 0
            while (cursor.moveToNext() && count < 500) {
                val row = columns.indices.map { index ->
                    runCatching { cursor.getString(index) }.getOrNull() ?: "NULL"
                }
                builder.append(row.joinToString(" | ")).append('\n')
                count++
            }
            if (count == 0) builder.append("（无数据）\n")
            return builder.toString().trimEnd()
        }
    }

    fun openDatabase(cache: File): SQLiteDatabase =
        SQLiteDatabase.openDatabase(cache.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
}

@Composable
fun DbEditorScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var cachePath by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    var tables by remember { mutableStateOf(emptyList<String>()) }
    var selectedTable by remember { mutableStateOf("") }
    var tableText by remember { mutableStateOf("") }
    var offset by remember { mutableStateOf(0) }
    var totalRows by remember { mutableStateOf(0) }
    var sql by remember { mutableStateOf("SELECT name FROM sqlite_master WHERE type='table';") }
    var sqlResult by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var database by remember { mutableStateOf<SQLiteDatabase?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun loadTable(db: SQLiteDatabase, table: String, newOffset: Int) {
        if (table.isBlank()) return
        val (columns, rows) = DbToolkit.loadRows(db, table, newOffset)
        val builder = StringBuilder()
        builder.append(table).append("（共 ").append(DbToolkit.countRows(db, table)).append(" 行）\n")
        builder.append(columns.joinToString(" | ")).append('\n')
        builder.append("-".repeat(40)).append('\n')
        rows.forEach { row -> builder.append(row.joinToString(" | ")).append('\n') }
        if (rows.isEmpty()) builder.append("（无数据）\n")
        tableText = builder.toString().trimEnd()
        offset = newOffset
    }

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择数据库文件")
            return
        }
        scope.launch {
            busy = true
            status = ""
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val cache = cacheCopy(
                        session.activity,
                        path,
                        "db_" + safeFileName(ToolIo.fileName(path)) + ".db"
                    )
                    val db = DbToolkit.openDatabase(cache)
                    cache.absolutePath to db
                }
            }
            busy = false
            if (result.isSuccess) {
                val (cache, db) = result.getOrThrow()
                database?.let { runCatching { it.close() } }
                database = db
                cachePath = cache
                opened = true
                tables = runCatching { DbToolkit.listTables(db) }.getOrDefault(emptyList())
                selectedTable = tables.firstOrNull() ?: ""
                totalRows = if (selectedTable.isNotEmpty()) {
                    runCatching { DbToolkit.countRows(db, selectedTable) }.getOrDefault(0)
                } else 0
                runCatching { loadTable(db, selectedTable, 0) }
                statusOk = true
                status = "已打开（副本编辑，修改后需保存回原文件）"
            } else {
                statusOk = false
                status = "打开失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun runSql() {
        val db = database ?: return
        if (sql.isBlank()) return
        scope.launch {
            busy = true
            val trimmed = sql.trim()
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val isQuery = trimmed.startsWith("select", true) ||
                        trimmed.startsWith("pragma", true) ||
                        trimmed.startsWith("with", true)
                    if (isQuery) {
                        DbToolkit.queryText(db, trimmed)
                    } else {
                        db.execSQL(trimmed)
                        "执行成功，影响 ${DbToolkit.countRows(db, selectedTable)} 行（当前表）"
                    }
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                sqlResult = result.getOrThrow()
                status = "SQL 执行完成"
                tables = runCatching { DbToolkit.listTables(db) }.getOrDefault(tables)
                if (selectedTable.isNotEmpty()) runCatching { loadTable(db, selectedTable, 0) }
            } else {
                status = "SQL 失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun saveBack() {
        val db = database ?: return
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    runCatching { db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() } }
                    db.close()
                    ToolIo.copyEntry(cachePath, path)
                    FileChangeBus.notify(path.substringBeforeLast('/', "/"))
                }
            }
            busy = false
            database = null
            opened = false
            statusOk = result.isSuccess
            status = if (result.isSuccess) "已保存回 $path" else "保存失败：${result.exceptionOrNull()?.message}"
        }
    }

    ToolPage(title = "数据库编辑器", onBack = {
        database?.let { runCatching { it.close() } }
        session.back()
    }) {
        ToolHint("SQLite 数据库浏览与编辑：在副本上执行 SQL，确认后写回原文件，避免直接损坏数据库。")
        SectionCard(title = "数据库文件") {
            PathInputRow("数据库", path, { path = it }, mode = PickerMode.FILE)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("打开副本", onClick = { open() }, enabled = !busy)
                ToolSmallButton("保存回原文件", onClick = { saveBack() }, enabled = opened && !busy)
            }
            if (busy) BusyRow("处理中…")
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        if (opened) {
            SectionCard(title = "数据表") {
                if (tables.isEmpty()) {
                    EmptyHint("没有可显示的数据表")
                } else {
                    OptionRow("表", tables, selectedTable) { name ->
                        selectedTable = name
                        val db = database ?: return@OptionRow
                        totalRows = runCatching { DbToolkit.countRows(db, name) }.getOrDefault(0)
                        runCatching { loadTable(db, name, 0) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolSmallButton("上一页", onClick = {
                            database?.let { db -> loadTable(db, selectedTable, (offset - DB_PAGE_SIZE).coerceAtLeast(0)) }
                        }, enabled = offset > 0)
                        ToolSmallButton("下一页", onClick = {
                            val next = offset + DB_PAGE_SIZE
                            database?.let { db ->
                                if (next < totalRows) loadTable(db, selectedTable, next)
                            }
                        }, enabled = offset + DB_PAGE_SIZE < totalRows)
                        ToolSmallButton("刷新", onClick = {
                            database?.let { db -> loadTable(db, selectedTable, offset) }
                        })
                    }
                }
            }
            if (tableText.isNotEmpty()) {
                ResultPanel(tableText, onCopy = {
                    clipboard.setText(AnnotatedString(tableText))
                    session.toast("已复制")
                })
            }
            SectionCard(title = "SQL 执行") {
                ToolTextField(sql, { sql = it }, "SQL 语句", singleLine = false, minLines = 3)
                ToolButton("执行 SQL", onClick = { runSql() }, enabled = !busy)
                if (sqlResult.isNotEmpty()) {
                    ResultPanel(sqlResult, onCopy = {
                        clipboard.setText(AnnotatedString(sqlResult))
                        session.toast("已复制")
                    })
                }
            }
        } else if (!busy) {
            EmptyHint("选择 .db / .sqlite 文件后点击打开副本")
        }
    }
}
