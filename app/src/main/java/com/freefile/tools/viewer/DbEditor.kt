package com.freefile.tools.viewer

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolTextField
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.freefile.tools.kit.WorkVerticalScrollbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// =====================================================================================
// F74 数据库编辑器
// 工作区式布局：顶部数据表标签 + 数据网格 + SQL 控制台 + 状态栏。
// 所有写操作在缓存副本上执行，确认后一键写回原文件，避免直接破坏数据库。
// =====================================================================================

private const val DB_PAGE_SIZE = 100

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
    ): Triple<List<String>, List<List<String>>, Int> {
        db.rawQuery(
            "SELECT * FROM ${quote(table)} LIMIT $limit OFFSET $offset",
            null
        ).use { cursor ->
            val columns = cursor.columnNames.toList()
            val rows = ArrayList<List<String>>()
            while (cursor.moveToNext()) {
                rows.add(columns.indices.map { index ->
                    val value = runCatching { cursor.getString(index) }.getOrNull() ?: "NULL"
                    if (value.length > 200) value.substring(0, 200) + "…" else value.replace('\n', ' ')
                })
            }
            val total = countRows(db, table)
            return Triple(columns, rows, total)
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
            builder.append('\n').append("-".repeat(48)).append('\n')
            var count = 0
            while (cursor.moveToNext() && count < 1000) {
                val row = columns.indices.map { index ->
                    runCatching { cursor.getString(index) }.getOrNull() ?: "NULL"
                }
                builder.append(row.joinToString(" | ")).append('\n')
                count++
            }
            if (count == 0) builder.append("（无数据）\n")
            builder.append("-".repeat(48)).append("\n$count 行")
            return builder.toString().trimEnd()
        }
    }

    fun schemaText(db: SQLiteDatabase): String {
        val builder = StringBuilder()
        db.rawQuery(
            "SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type DESC, name",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                builder.append(cursor.getString(0)).append(":\n")
                builder.append(cursor.getString(1)).append("\n\n")
            }
        }
        return if (builder.isEmpty()) "（无结构信息）" else builder.toString().trimEnd()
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
    var columns by remember { mutableStateOf(emptyList<String>()) }
    var rows by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var offset by remember { mutableStateOf(0) }
    var totalRows by remember { mutableStateOf(0) }
    var sqlPanel by remember { mutableStateOf(false) }
    var sql by remember { mutableStateOf("SELECT name FROM sqlite_master WHERE type='table';") }
    var sqlResult by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var database by remember { mutableStateOf<SQLiteDatabase?>(null) }
    var showOpenDialog by remember { mutableStateOf(false) }
    var showSchemaDialog by remember { mutableStateOf(false) }
    var schemaText by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val gridState = rememberLazyListState()

    fun loadTable(db: SQLiteDatabase, table: String, newOffset: Int) {
        if (busy) return
        if (table.isBlank()) {
            columns = emptyList()
            rows = emptyList()
            return
        }
        runCatching { DbToolkit.loadRows(db, table, newOffset) }
            .onSuccess { (cols, data, total) ->
                columns = cols
                rows = data
                totalRows = total
                offset = newOffset
            }
            .onFailure {
                statusOk = false
                status = "读取表失败：${it.message}"
            }
    }

    fun open() {
        if (busy) return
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
                showOpenDialog = false
                loadTable(db, selectedTable, 0)
                statusOk = true
                status = "已打开副本，共 ${tables.size} 张表"
            } else {
                statusOk = false
                status = "打开失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun runSql() {
        val db = database ?: return
        if (busy || sql.isBlank()) return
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
                        "执行成功（当前表 ${totalRows} 行）"
                    }
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                sqlResult = result.getOrThrow()
                status = "SQL 执行完成"
                tables = runCatching { DbToolkit.listTables(db) }.getOrDefault(tables)
                if (selectedTable.isNotEmpty()) loadTable(db, selectedTable, 0)
            } else {
                sqlResult = "错误：${result.exceptionOrNull()?.message}"
                status = "SQL 失败"
            }
        }
    }

    fun saveBack() {
        val db = database ?: return
        if (busy) return
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    runCatching { db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() } }
                    db.close()
                    ToolIo.copyEntry(cachePath, path)
                }
            }
            if (result.isSuccess) {
                database = null
                opened = false
                FileChangeBus.notify(path.substringBeforeLast('/', "/"))
            } else {
                // 写回前必须关闭 SQLite；失败时重新打开缓存副本，保留现场供用户重试。
                database = runCatching {
                    withContext(Dispatchers.IO) { DbToolkit.openDatabase(File(cachePath)) }
                }.getOrNull()
                opened = database != null
            }
            busy = false
            statusOk = result.isSuccess
            status = if (result.isSuccess) {
                "已保存回 $path"
            } else {
                val detail = result.exceptionOrNull()?.message ?: "未知错误"
                if (opened) "保存失败：$detail；已保留当前副本，可重试" else "保存失败：$detail；请重新打开副本"
            }
        }
    }

    ToolWorkspace(
        title = "数据库编辑器",
        onBack = {
            database?.let { runCatching { it.close() } }
            session.back()
        },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "打开数据库副本", { showOpenDialog = true })
            WorkIconButton(Icons.Rounded.Save, "保存回原文件", { saveBack() }, enabled = opened && !busy)
            WorkIconButton(Icons.Rounded.Refresh, "刷新当前表", {
                database?.let { loadTable(it, selectedTable, offset) }
            }, enabled = opened)
        },
        toolbar = {
            WorkChip("SQL 控制台", { sqlPanel = !sqlPanel }, icon = Icons.Rounded.PlayArrow, selected = sqlPanel)
            WorkChip("表结构", {
                val db = database ?: return@WorkChip
                schemaText = runCatching { DbToolkit.schemaText(db) }.getOrDefault("读取失败")
                showSchemaDialog = true
            }, enabled = opened)
            WorkChip("上一页", {
                database?.let { loadTable(it, selectedTable, (offset - DB_PAGE_SIZE).coerceAtLeast(0)) }
            }, enabled = opened && offset > 0)
            WorkChip("下一页", {
                database?.let {
                    val next = offset + DB_PAGE_SIZE
                    if (next < totalRows) loadTable(it, selectedTable, next)
                }
            }, enabled = opened && offset + DB_PAGE_SIZE < totalRows)
            WorkChip("复制整页", {
                if (rows.isEmpty()) return@WorkChip
                val text = buildString {
                    appendLine(columns.joinToString(" | "))
                    rows.forEach { appendLine(it.joinToString(" | ")) }
                }
                clipboard.setText(AnnotatedString(text))
                session.toast("已复制当前页")
            }, enabled = rows.isNotEmpty())
            if (busy) WorkStatus("处理中…", emphasis = true)
        },
        status = {
            WorkStatus(if (opened) "已连接副本" else "未打开", emphasis = opened)
            WorkStatus("表 ${selectedTable.ifEmpty { "-" }}")
            WorkStatus("列 ${columns.size}")
            WorkStatus("行 ${if (rows.isEmpty()) 0 else offset + 1}-${offset + rows.size}/$totalRows", mono = true)
            WorkStatus(if (sqlPanel) "SQL 面板" else "数据视图")
            if (status.isNotEmpty()) WorkStatus(status, emphasis = !statusOk)
        }
    ) {
        if (!opened) {
            if (busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    WorkStatus("正在打开数据库副本…", emphasis = true)
                }
            } else {
                WorkEmpty(
                    icon = Icons.Rounded.Storage,
                    title = "打开 SQLite 数据库",
                    hint = "在缓存副本上浏览/执行 SQL，确认后写回原文件",
                    actionText = "选择数据库",
                    onAction = { showOpenDialog = true }
                )
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                if (tables.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(tables) { table ->
                            WorkChip(table, {
                                if (selectedTable == table) return@WorkChip
                                selectedTable = table
                                sqlResult = ""
                                database?.let { loadTable(it, table, 0) }
                                scope.launch { gridState.scrollToItem(0) }
                            }, selected = selectedTable == table)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (sqlPanel) {
                    SqlPanel(
                        sql = sql,
                        onSqlChange = { sql = it },
                        onRun = { runSql() },
                        result = sqlResult,
                        busy = busy
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (columns.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        WorkStatus("当前表没有可显示的列", emphasis = true)
                    }
                } else {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        DataGrid(
                            columns = columns,
                            rows = rows,
                            startIndex = offset,
                            state = gridState,
                            onCellClick = { value ->
                                clipboard.setText(AnnotatedString(value))
                                session.toast("已复制单元格")
                            }
                        )
                    }
                }
            }
        }
    }

    if (showOpenDialog) {
        AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("打开数据库") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("数据库文件", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "打开时会复制到缓存目录，原文件不会被直接修改。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { TextButton(onClick = { open() }) { Text("打开") } },
            dismissButton = { TextButton(onClick = { showOpenDialog = false }) { Text("取消") } }
        )
    }

    if (showSchemaDialog) {
        AlertDialog(
            onDismissRequest = { showSchemaDialog = false },
            title = { Text("表结构") },
            text = {
                val scroll = rememberScrollState()
                Text(
                    schemaText,
                    modifier = Modifier.fillMaxWidth().height(360.dp).horizontalScroll(scroll),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(schemaText))
                    showSchemaDialog = false
                }) { Text("复制") }
            },
            dismissButton = { TextButton(onClick = { showSchemaDialog = false }) { Text("关闭") } }
        )
    }
}

/** SQL 控制台：输入框 + 执行 + 结果区，固定高度，不挤压数据网格。 */
@Composable
private fun SqlPanel(
    sql: String,
    onSqlChange: (String) -> Unit,
    onRun: () -> Unit,
    result: String,
    busy: Boolean
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ToolTextField(sql, onSqlChange, "SQL（SELECT / UPDATE / DELETE …）", singleLine = false, minLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                WorkChip("执行", onRun, icon = Icons.Rounded.PlayArrow, enabled = !busy)
                if (busy) WorkStatus("执行中…", emphasis = true)
            }
            if (result.isNotEmpty()) {
                Text(
                    result,
                    modifier = Modifier.fillMaxWidth().height(140.dp)
                        .horizontalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/** 数据网格：左侧行号 + 可横向滚动的列，表头固定。 */
@Composable
private fun DataGrid(
    columns: List<String>,
    rows: List<List<String>>,
    startIndex: Int,
    state: androidx.compose.foundation.lazy.LazyListState,
    onCellClick: (String) -> Unit
) {
    val cellWidth = 128.dp
    val indexWidth = 42.dp
    val tableWidth = cellWidth * columns.size
    val headerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val horizontal = rememberScrollState()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(headerColor).padding(vertical = 6.dp)) {
                Text(
                    "#",
                    modifier = Modifier.width(indexWidth).padding(start = 6.dp),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace, fontSize = 10.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.weight(1f).horizontalScroll(horizontal)) {
                    Row(Modifier.width(tableWidth)) {
                        columns.forEach { column ->
                            Text(
                                column,
                                modifier = Modifier.width(cellWidth).padding(start = 6.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(rows) { rowIndex, row ->
                    Row(
                        Modifier.fillMaxWidth()
                            .background(
                                if (rowIndex % 2 == 0) Color.Transparent
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.14f)
                            )
                            .padding(vertical = 5.dp)
                    ) {
                        Text(
                            (startIndex + rowIndex + 1).toString(),
                            modifier = Modifier.width(indexWidth).padding(start = 6.dp),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace, fontSize = 9.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Row(Modifier.weight(1f).horizontalScroll(horizontal)) {
                            Row(Modifier.width(tableWidth)) {
                                columns.indices.forEach { column ->
                                    val value = row.getOrNull(column) ?: ""
                                    Text(
                                        value,
                                        modifier = Modifier.width(cellWidth)
                                            .clickable { onCellClick(value) }
                                            .padding(horizontal = 6.dp),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace, fontSize = 11.sp
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                if (rows.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            WorkStatus("（无数据）")
                        }
                    }
                }
            }
        }
        WorkVerticalScrollbar(
            state = state,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
        )
    }
}
