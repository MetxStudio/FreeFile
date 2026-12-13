package com.freefile.ui.terminal

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.freefile.R
import com.freefile.shell.SuProvider
import com.freefile.terminal.TerminalManager
import com.freefile.terminal.TerminalPalettes
import com.freefile.terminal.TerminalShortcut
import com.freefile.terminal.TerminalTab
import com.freefile.terminal.TerminalWorkspace
import com.termux.view.TerminalView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

private const val TAG = "TerminalScreen"
private const val SHIZUKU_TERMINAL_PERMISSION = 1421

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TerminalScreen(
    initialPaths: List<String> = emptyList(),
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val workspace = remember { TerminalWorkspace.apply { initialize(context) } }
    val workspaceState by workspace.state.collectAsState()
    val settings by workspace.settings.collectAsState()
    val tabs = workspaceState.tabs
    val activeId = workspaceState.activeId
    val activeTab = tabs.firstOrNull { it.id == activeId }
    val palette = TerminalPalettes.get(settings.paletteId)
    val scope = rememberCoroutineScope()
    val imm = remember(context) {
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    }

    var lastBackTime by remember { mutableStateOf(0L) }
    var showFnRow by remember { mutableStateOf(false) }
    var ctrlState by remember(activeId) { mutableStateOf(ModState.OFF) }
    var altState by remember(activeId) { mutableStateOf(ModState.OFF) }
    var pathsHandled by remember { mutableStateOf(false) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var showDrawer by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<TerminalTab?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var showNewTabDialog by remember { mutableStateOf(false) }
    var showIdentityDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var customShellInput by remember { mutableStateOf("") }
    var creatingSession by remember { mutableStateOf(false) }
    val toastPressAgain = stringResource(R.string.terminal_press_back_again)

    fun showKeyboard(view: TerminalView) {
        view.requestFocus()
        imm?.showSoftInput(view, InputMethodManager.SHOW_FORCED)
    }

    fun installViewClient(view: TerminalView, tabId: String) {
        view.setTerminalViewClient(
            W1TerminalViewClient(
                tabId = tabId,
                workspace = workspace,
                ctrlState = { ctrlState },
                altState = { altState },
                onModifierUsed = {
                    if (ctrlState == ModState.ONCE) ctrlState = ModState.OFF
                    if (altState == ModState.ONCE) altState = ModState.OFF
                },
                onSingleTap = { if (!view.isSelectingText) showKeyboard(view) },
                onCopyModeChanged = { selecting ->
                    if (selecting) imm?.hideSoftInputFromWindow(view.windowToken, 0)
                }
            )
        )
    }

    fun openTab(
        mode: TerminalManager.Mode,
        customShell: String? = null,
        inheritedHistory: List<String> = emptyList()
    ) {
        if (creatingSession) return
        creatingSession = true
        scope.launch {
            try {
                if (mode == TerminalManager.Mode.ROOT || mode == TerminalManager.Mode.TERMUX) {
                    SuProvider.recheck()
                    val rootReady = withContext(Dispatchers.IO) { SuProvider.isReady() }
                    if (!rootReady) {
                        throw IllegalStateException(context.getString(R.string.terminal_w1_root_unavailable))
                    }
                }
                if (mode == TerminalManager.Mode.SHIZUKU) {
                    val unavailableReason = withContext(Dispatchers.IO) {
                        runCatching {
                            when {
                                !Shizuku.pingBinder() -> R.string.terminal_w1_shizuku_not_running
                                Shizuku.getVersion() < 10 -> R.string.terminal_w1_shizuku_version
                                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                                    R.string.terminal_w1_shizuku_permission_required
                                else -> null
                            }
                        }.getOrDefault(R.string.terminal_w1_shizuku_not_running)
                    }
                    if (unavailableReason != null) {
                        if (unavailableReason == R.string.terminal_w1_shizuku_permission_required) {
                            runCatching { Shizuku.requestPermission(SHIZUKU_TERMINAL_PERMISSION) }
                        }
                        throw IllegalStateException(context.getString(unavailableReason))
                    }
                }
                val tab = workspace.createTab(mode, customShell, inheritedHistory)
                val label = when (mode) {
                    TerminalManager.Mode.NORMAL -> context.getString(R.string.terminal_w1_identity_normal)
                    TerminalManager.Mode.ROOT -> context.getString(R.string.terminal_w1_identity_root)
                    TerminalManager.Mode.SHIZUKU -> context.getString(R.string.terminal_w1_identity_shizuku)
                    TerminalManager.Mode.TERMUX -> context.getString(R.string.terminal_mode_termux)
                    TerminalManager.Mode.CUSTOM -> tab.title
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.terminal_w1_identity_created, label),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (error: Throwable) {
                Log.e(TAG, "Unable to create terminal session", error)
                Toast.makeText(
                    context,
                    error.message ?: context.getString(R.string.terminal_w1_identity_failed),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                creatingSession = false
            }
        }
    }

    fun closeTab(id: String) {
        if (workspace.closeTab(id)) {
            showDrawer = false
            workspace.persistNow()
            onBack()
        }
    }

    fun tryExit() {
        val now = System.currentTimeMillis()
        if (now - lastBackTime < 2000L) {
            workspace.persistNow()
            onBack()
        } else {
            lastBackTime = now
            Toast.makeText(context, toastPressAgain, Toast.LENGTH_SHORT).show()
        }
    }

    fun copyVisibleText() {
        val tab = activeTab ?: return
        val view = terminalViewRef?.takeIf { it.mTermSession === tab.session }
        val text = workspace.visibleText(tab.id, view?.topRow ?: 0)
        if (text.isEmpty()) {
            Toast.makeText(context, R.string.terminal_w1_no_text_to_copy, Toast.LENGTH_SHORT).show()
        } else {
            workspace.copyToClipboard(text)
            Toast.makeText(context, R.string.terminal_w1_copied, Toast.LENGTH_SHORT).show()
        }
    }

    fun pasteClipboard() {
        val tab = activeTab ?: return
        val pasted = workspace.pasteFromClipboard(tab.id)
        if (!pasted) Toast.makeText(context, R.string.terminal_w1_clipboard_empty, Toast.LENGTH_SHORT).show()
    }

    fun onShortcut(shortcut: TerminalShortcut) {
        val tab = activeTab ?: return
        val id = tab.id
        when (shortcut) {
            TerminalShortcut.CTRL -> ctrlState = if (ctrlState == ModState.OFF) ModState.ONCE else ModState.OFF
            TerminalShortcut.ALT -> altState = if (altState == ModState.OFF) ModState.ONCE else ModState.OFF
            TerminalShortcut.FN -> showFnRow = !showFnRow
            TerminalShortcut.COPY -> copyVisibleText()
            TerminalShortcut.PASTE -> pasteClipboard()
            TerminalShortcut.UP, TerminalShortcut.DOWN -> {
                val direction = if (shortcut == TerminalShortcut.UP) -1 else 1
                if (!workspace.recallHistory(id, direction)) {
                    workspace.writeText(id, if (direction < 0) "\u001b[A" else "\u001b[B", false)
                }
            }
            TerminalShortcut.LEFT, TerminalShortcut.RIGHT,
            TerminalShortcut.HOME, TerminalShortcut.END -> {
                val (keyCode, sequence) = when (shortcut) {
                    TerminalShortcut.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT to "\u001b[D"
                    TerminalShortcut.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT to "\u001b[C"
                    TerminalShortcut.HOME -> KeyEvent.KEYCODE_MOVE_HOME to "\u001b[H"
                    else -> KeyEvent.KEYCODE_MOVE_END to "\u001b[F"
                }
                workspace.recordSpecialKey(id, keyCode)
                workspace.writeText(id, sequence, false)
            }
            TerminalShortcut.ESC -> workspace.writeText(id, "\u001b", false)
            TerminalShortcut.TAB -> workspace.writeText(id, "\t", false)
            TerminalShortcut.PAGE_UP -> workspace.writeText(id, "\u001b[5~", false)
            TerminalShortcut.PAGE_DOWN -> workspace.writeText(id, "\u001b[6~", false)
            TerminalShortcut.CTRL_C -> workspace.writeText(id, "\u0003")
            TerminalShortcut.CTRL_D -> workspace.writeText(id, "\u0004")
            TerminalShortcut.CTRL_L -> workspace.writeText(id, "\u000c")
            TerminalShortcut.CTRL_Z -> workspace.writeText(id, "\u001a")
            TerminalShortcut.CTRL_R -> workspace.writeText(id, "\u0012")
            TerminalShortcut.PIPE -> workspace.writeText(id, "|")
            TerminalShortcut.DASH -> workspace.writeText(id, "-")
            TerminalShortcut.TILDE -> workspace.writeText(id, "~")
        }
        if (shortcut != TerminalShortcut.CTRL && shortcut != TerminalShortcut.ALT) {
            if (ctrlState == ModState.ONCE) ctrlState = ModState.OFF
            if (altState == ModState.ONCE) altState = ModState.OFF
        }
    }

    DisposableEffect(Unit) {
        val listener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_TERMINAL_PERMISSION) {
                Toast.makeText(
                    context,
                    if (grantResult == PackageManager.PERMISSION_GRANTED)
                        R.string.terminal_w1_shizuku_permission_granted
                    else R.string.terminal_w1_shizuku_permission_denied,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        onDispose {
            Shizuku.removeRequestPermissionResultListener(listener)
            // 页面只释放视图和持久化快照，不结束进程级工作区中的 shell。
            workspace.persistNow()
        }
    }

    LaunchedEffect(Unit) {
        try {
            workspace.ensureInitialTab()
        } catch (error: Throwable) {
            Log.e(TAG, "Initial terminal session failed", error)
            Toast.makeText(context, error.message ?: error.toString(), Toast.LENGTH_LONG).show()
        }
    }

    // 保留初始 cd + ls；回到已存活工作区且没有新路径时不重复执行。
    LaunchedEffect(tabs.size, initialPaths, pathsHandled) {
        if (initialPaths.isEmpty() || pathsHandled) return@LaunchedEffect
        val first = tabs.firstOrNull { it.isRunning } ?: return@LaunchedEffect
        try {
            val (dir, files) = resolveInitialPaths(initialPaths)
            val command = if (dir != null) {
                buildString {
                    append("cd ").append(shellQuote(dir)).append(" && clear")
                    when {
                        files.size == 1 -> append(" && ls -la ").append(shellQuote(files[0]))
                        files.isEmpty() -> append(" && ls -la")
                        else -> {
                            append(" && ls -la")
                            files.forEach { append(' ').append(shellQuote(it)) }
                        }
                    }
                }
            } else {
                buildString {
                    append("ls -la")
                    initialPaths.forEach { append(' ').append(shellQuote(it)) }
                }
            }
            workspace.writeText(first.id, "$command\n")
            if (dir != null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.terminal_cd_hint, dir),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (error: Throwable) {
            Log.e(TAG, "Initial path handling failed", error)
        } finally {
            pathsHandled = true
        }
    }

    BackHandler(enabled = true) {
        if (showDrawer) showDrawer = false else tryExit()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Black,
            topBar = {
                Surface(color = Color.Black) {
                    TopAppBar(
                        colors = TopAppBarDefaults.smallTopAppBarColors(containerColor = Color.Black),
                        title = {
                            Text(
                                text = stringResource(R.string.terminal_title) +
                                    (activeTab?.let { "  ·  ${it.title}" } ?: ""),
                                color = Color.White
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { showDrawer = true }) {
                                Icon(
                                    Icons.Rounded.Menu,
                                    contentDescription = stringResource(R.string.terminal_tabs),
                                    tint = Color.White
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { tryExit() }) {
                                Icon(Icons.Rounded.ArrowBack, contentDescription = null, tint = Color.White)
                            }
                            IconButton(onClick = { openTab(TerminalManager.Mode.NORMAL) }, enabled = !creatingSession) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.terminal_new_tab),
                                    tint = Color.White
                                )
                            }
                            IconButton(onClick = { showNewTabDialog = true }) {
                                Icon(
                                    Icons.Rounded.MoreHoriz,
                                    contentDescription = stringResource(R.string.terminal_new_tab_more),
                                    tint = Color.White
                                )
                            }
                            IconButton(onClick = {
                                terminalViewRef?.let(::showKeyboard)
                                    ?: Toast.makeText(context, R.string.terminal_loading, Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(
                                    Icons.Rounded.Keyboard,
                                    contentDescription = stringResource(R.string.terminal_keyboard),
                                    tint = Color.White
                                )
                            }
                        }
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                if (settings.shortcutBarVisible && settings.shortcuts.isNotEmpty()) {
                    KeyBoardBar(
                        shortcuts = settings.shortcuts,
                        ctrlState = ctrlState,
                        altState = altState,
                        showFnRow = showFnRow,
                        onShortcut = ::onShortcut,
                        onRawData = { data ->
                            activeTab?.let { tab ->
                                if (data == "\u001b[3~") {
                                    workspace.recordSpecialKey(tab.id, KeyEvent.KEYCODE_FORWARD_DEL)
                                }
                                workspace.writeText(tab.id, data, false)
                            }
                        },
                        onModifierLong = { shortcut ->
                            when (shortcut) {
                                TerminalShortcut.CTRL -> ctrlState =
                                    if (ctrlState == ModState.LOCK) ModState.OFF else ModState.LOCK
                                TerminalShortcut.ALT -> altState =
                                    if (altState == ModState.LOCK) ModState.OFF else ModState.LOCK
                                else -> Unit
                            }
                        }
                    )
                }

                if (activeTab != null && activeTab.restoredSnapshot) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(Color(palette.background))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF332700))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.terminal_w1_snapshot_notice),
                                color = Color(0xFFFFE0A3),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    openTab(
                                        activeTab.mode,
                                        activeTab.customShell,
                                        activeTab.history.entriesSnapshot()
                                    )
                                },
                                enabled = !creatingSession
                            ) {
                                Text(stringResource(R.string.terminal_w1_new_shell))
                            }
                        }
                        SelectionContainer(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp)
                        ) {
                            Text(
                                text = activeTab.snapshotText.ifEmpty {
                                    stringResource(R.string.terminal_w1_snapshot_empty)
                                },
                                color = Color(palette.foreground),
                                fontFamily = FontFamily.Monospace,
                                fontSize = settings.fontSizeSp.sp,
                                lineHeight = (settings.fontSizeSp + 3).sp
                            )
                        }
                    }
                } else if (activeTab?.session != null) {
                    val session = activeTab.session
                    if (!activeTab.isRunning) {
                        Text(
                            stringResource(R.string.terminal_w1_session_finished),
                            color = Color(0xFFFFB4AB),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF3B1414))
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                    AndroidView(
                        factory = { ctx ->
                            val view = TerminalView(ctx, null)
                            view.setTextSize(terminalTextSizePx(ctx, settings.fontSizeSp))
                            view.setTypeface(Typeface.MONOSPACE)
                            view.isFocusable = true
                            view.isFocusableInTouchMode = true
                            view.setVerticalScrollBarEnabled(true)
                            view.setHorizontalScrollBarEnabled(false)
                            view.scrollBarStyle = android.view.View.SCROLLBARS_INSIDE_OVERLAY
                            view.setOnTouchListener { touched, event ->
                                if (event.action == MotionEvent.ACTION_UP) {
                                    touched.performClick()
                                    if (!view.isSelectingText && activeTab.isRunning) showKeyboard(view)
                                }
                                false
                            }
                            view.setOnClickListener { it.requestFocus() }
                            installViewClient(view, activeTab.id)
                            view.tag = settings.fontSizeSp to settings.paletteId
                            try {
                                view.attachSession(session)
                                TerminalPalettes.apply(session, palette)
                                view.onScreenUpdated()
                                terminalViewRef = view
                                if (activeTab.isRunning) {
                                    view.post { showKeyboard(view) }
                                }
                            } catch (error: Throwable) {
                                Log.e(TAG, "Attaching terminal view failed", error)
                            }
                            view
                        },
                        update = { view ->
                            workspaceState.revision
                            if ((view.mClient as? W1TerminalViewClient)?.tabId != activeTab.id) {
                                installViewClient(view, activeTab.id)
                            }
                            val viewSettings = settings.fontSizeSp to settings.paletteId
                            if (view.tag != viewSettings) {
                                view.setTextSize(terminalTextSizePx(view.context, settings.fontSizeSp))
                                view.tag = viewSettings
                                TerminalPalettes.apply(session, palette)
                            }
                            if (view.mTermSession !== session) view.attachSession(session)
                            view.onScreenUpdated()
                            terminalViewRef = view
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.terminal_loading),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showDrawer,
            enter = fadeIn(animationSpec = tween(200)) +
                slideInHorizontally(initialOffsetX = { -it / 2 }, animationSpec = tween(250)),
            exit = fadeOut(animationSpec = tween(200)) +
                slideOutHorizontally(targetOffsetX = { -it / 2 }, animationSpec = tween(200)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable { showDrawer = false }
                )
                Surface(
                    color = Color(0xFF151515),
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.84f),
                    shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.terminal_tabs),
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                tabs.size.toString(),
                                color = Color(0xFF888888),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                        ) {
                            tabs.forEach { tab ->
                                val selected = tab.id == activeId
                                Surface(
                                    color = if (selected) Color(0xFF2563EB).copy(alpha = 0.15f)
                                    else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp)
                                        .clickable {
                                            workspace.selectTab(tab.id)
                                            showDrawer = false
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            modeLabel(tab),
                                            color = if (selected) Color(0xFF60A5FA) else Color(0xFF777777),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                tab.title,
                                                color = if (selected) Color.White else Color(0xFFB0B0B0),
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            if (tab.restoredSnapshot || !tab.isRunning) {
                                                Text(
                                                    stringResource(
                                                        if (tab.restoredSnapshot) R.string.terminal_w1_session_snapshot
                                                        else R.string.terminal_w1_session_finished
                                                    ),
                                                    color = Color(0xFFAAAAAA),
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                renameTarget = tab
                                                renameInput = tab.title
                                            },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Edit,
                                                contentDescription = stringResource(R.string.rename),
                                                tint = Color(0xFF888888),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { closeTab(tab.id) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Close,
                                                contentDescription = stringResource(R.string.terminal_close_tab),
                                                tint = Color(0xFF888888),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        DrawerAction(stringResource(R.string.terminal_new_tab)) {
                            showNewTabDialog = true
                            showDrawer = false
                        }
                        DrawerAction(stringResource(R.string.terminal_w1_identity_title)) {
                            showIdentityDialog = true
                            showDrawer = false
                        }
                        DrawerAction(stringResource(R.string.terminal_w1_settings)) {
                            showSettingsDialog = true
                            showDrawer = false
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    renameTarget?.let { workspace.renameTab(it.id, renameInput) }
                    renameTarget = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showNewTabDialog) {
        AlertDialog(
            onDismissRequest = { if (!creatingSession) showNewTabDialog = false },
            title = { Text(stringResource(R.string.terminal_new_tab)) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    NewModeButton(stringResource(R.string.terminal_mode_normal), "/system/bin/sh", !creatingSession) {
                        openTab(TerminalManager.Mode.NORMAL)
                        showNewTabDialog = false
                    }
                    NewModeButton(stringResource(R.string.terminal_mode_root), "su", !creatingSession) {
                        openTab(TerminalManager.Mode.ROOT)
                        showNewTabDialog = false
                    }
                    NewModeButton(
                        stringResource(R.string.terminal_w1_identity_shizuku),
                        stringResource(R.string.terminal_w1_shizuku_pipe_note),
                        !creatingSession
                    ) {
                        openTab(TerminalManager.Mode.SHIZUKU)
                        showNewTabDialog = false
                    }
                    NewModeButton(stringResource(R.string.terminal_mode_termux), "Termux bash", !creatingSession) {
                        openTab(TerminalManager.Mode.TERMUX)
                        showNewTabDialog = false
                    }
                    Text(
                        stringResource(R.string.terminal_custom_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    OutlinedTextField(
                        value = customShellInput,
                        onValueChange = { customShellInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.terminal_custom_placeholder)) },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (customShellInput.isNotBlank()) {
                            openTab(TerminalManager.Mode.CUSTOM, customShellInput.trim())
                            customShellInput = ""
                            showNewTabDialog = false
                        }
                    },
                    enabled = customShellInput.isNotBlank() && !creatingSession
                ) { Text(stringResource(R.string.terminal_custom_open)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    customShellInput = ""
                    showNewTabDialog = false
                }, enabled = !creatingSession) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showIdentityDialog) {
        ExecutionIdentityDialog(
            currentMode = activeTab?.mode,
            busy = creatingSession,
            onSelect = { mode ->
                openTab(mode)
                showIdentityDialog = false
            },
            onDismiss = { showIdentityDialog = false }
        )
    }
    if (showSettingsDialog) {
        TerminalSettingsDialog(workspace = workspace, onDismiss = { showSettingsDialog = false })
    }
}

@Composable
private fun DrawerAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(label, color = Color(0xFF60A5FA))
        }
    }
}

@Composable
private fun NewModeButton(
    label: String,
    detail: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(label)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun modeLabel(tab: TerminalTab): String = when (tab.mode) {
    TerminalManager.Mode.NORMAL -> "sh"
    TerminalManager.Mode.ROOT -> "root"
    TerminalManager.Mode.SHIZUKU -> "sz"
    TerminalManager.Mode.TERMUX -> "bash"
    TerminalManager.Mode.CUSTOM -> "bin"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeyBoardBar(
    shortcuts: List<TerminalShortcut>,
    ctrlState: ModState,
    altState: ModState,
    showFnRow: Boolean,
    onShortcut: (TerminalShortcut) -> Unit,
    onRawData: (String) -> Unit,
    onModifierLong: (TerminalShortcut) -> Unit
) {
    Surface(color = Color.Black) {
        Column {
            listOf(1, 2).forEach { row ->
                val keys = shortcuts.filter { it.row == row }
                if (keys.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        keys.forEach { shortcut ->
                            when (shortcut) {
                                TerminalShortcut.CTRL, TerminalShortcut.ALT -> {
                                    val state = if (shortcut == TerminalShortcut.CTRL) ctrlState else altState
                                    val base = if (shortcut == TerminalShortcut.CTRL) "Ctrl" else "Alt"
                                    val label = when (state) {
                                        ModState.OFF -> base
                                        ModState.ONCE -> base.uppercase() + " *"
                                        ModState.LOCK -> base.uppercase() + " ✓"
                                    }
                                    ModifierKey(
                                        label = label,
                                        state = state,
                                        onClick = { onShortcut(shortcut) },
                                        onLongClick = { onModifierLong(shortcut) }
                                    )
                                }
                                else -> TerminalKey(
                                    label = shortcutLabel(shortcut),
                                    highlight = shortcut == TerminalShortcut.FN && showFnRow,
                                    onClick = { onShortcut(shortcut) }
                                )
                            }
                        }
                    }
                }
            }
            if (showFnRow && shortcuts.contains(TerminalShortcut.FN)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val functionKeys = listOf(
                        "\u001bOP" to "F1", "\u001bOQ" to "F2",
                        "\u001bOR" to "F3", "\u001bOS" to "F4",
                        "\u001b[15~" to "F5", "\u001b[17~" to "F6",
                        "\u001b[18~" to "F7", "\u001b[19~" to "F8",
                        "\u001b[20~" to "F9", "\u001b[21~" to "F10",
                        "\u001b[23~" to "F11", "\u001b[24~" to "F12",
                        "\u001b[2~" to "Ins", "\u001b[3~" to "Del"
                    )
                    functionKeys.forEach { (sequence, label) ->
                        TerminalKey(label) { onRawData(sequence) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModifierKey(
    label: String,
    state: ModState,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Surface(
        color = when (state) {
            ModState.OFF -> Color(0xFF2D2D2D)
            ModState.ONCE -> Color(0xFFB07A1A)
            ModState.LOCK -> Color(0xFF3B6EA5)
        },
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            label,
            color = Color.White,
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TerminalKey(
    label: String,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        color = if (highlight) Color(0xFF3B6EA5) else Color(0xFF2D2D2D),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            label,
            color = Color.White,
            modifier = Modifier
                .combinedClickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

private fun terminalTextSizePx(context: Context, sizeSp: Int): Int =
    (context.resources.displayMetrics.scaledDensity * sizeSp).toInt().coerceAtLeast(1)

private fun resolveInitialPaths(paths: List<String>): Pair<String?, List<String>> {
    if (paths.isEmpty()) return Pair(null, emptyList())
    val firstPath = paths.first().trimEnd('/')
    if (firstPath.isEmpty() || firstPath == "/") return Pair("/", emptyList())
    val firstFile = File(firstPath)
    val targetDir = when {
        firstFile.isDirectory -> firstPath
        firstFile.exists() -> firstFile.parent ?: firstPath
        else -> {
            val index = firstPath.lastIndexOf('/')
            if (index > 0) firstPath.substring(0, index) else "/"
        }
    }
    val fileNames = paths.mapNotNull { path ->
        val file = File(path)
        val parent = file.parent
        if (file.isDirectory) null
        else if (parent != null && File(targetDir).absolutePath == File(parent).absolutePath) file.name
        else if (parent == null && targetDir == "/") file.name
        else null
    }
    return Pair(targetDir, fileNames)
}

private fun shellQuote(value: String): String {
    if (value.isEmpty()) return "''"
    if (value.all { it.isLetterOrDigit() || it in setOf('/', '.', '-', '_', '+', ':', '~', '=') }) {
        return value
    }
    return "'" + value.replace("'", "'\\''") + "'"
}
