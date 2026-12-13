package com.freefile.ui.core

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.R
import com.freefile.vfs.ArchiveEngine

/**
 * 面包屑导航：逐级显示路径，点击跳转；下拉切换同级兄弟目录（后续实现）。
 *
 * @param path 当前目录路径（用 '/' 分隔）
 * @param onNavigate 点击某一级时回调该级完整路径
 */
@Composable
fun Breadcrumb(
    path: String,
    modifier: Modifier = Modifier,
    onNavigate: (String) -> Unit = {}
) {
    if (path.isEmpty()) {
        Text(
            text = stringResource(R.string.unauthorized_dir),
            modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val rootPath = breadcrumbRoot(path)
    val segments = breadcrumbSegments(path)
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Home,
            contentDescription = stringResource(R.string.root_dir),
            modifier = Modifier
                .padding(end = 4.dp)
                .clickable { onNavigate(rootPath) },
            tint = MaterialTheme.colorScheme.primary
        )
        segments.forEachIndexed { index, segment ->
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                modifier = Modifier.padding(horizontal = 2.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = segment.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .clickable { onNavigate(segment.path) }
                    .padding(vertical = 2.dp),
                color = if (index == segments.lastIndex)
                    MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private data class BreadcrumbSegment(val label: String, val path: String)

private fun breadcrumbRoot(path: String): String = if (path.startsWith("remote://")) {
    val location = path.removePrefix("remote://").trim('/').substringBefore('/')
    "remote://$location/"
} else {
    "/"
}

private fun breadcrumbSegments(path: String): List<BreadcrumbSegment> = when {
    path.startsWith("remote://") -> {
        val parts = path.removePrefix("remote://").trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) emptyList() else {
            val root = "remote://${parts.first()}/"
            val result = ArrayList<BreadcrumbSegment>(parts.size)
            result += BreadcrumbSegment(parts.first(), root)
            var accumulated = root.trimEnd('/')
            parts.drop(1).forEach { name ->
                accumulated += "/$name"
                result += BreadcrumbSegment(name, accumulated)
            }
            result
        }
    }
    ArchiveEngine.isArchivePath(path) -> {
        val archive = ArchiveEngine.archiveOf(path)
        val archiveRoot = ArchiveEngine.buildPath(archive, "")
        val result = localBreadcrumbSegments(archive, archiveRoot).toMutableList()
        var inner = ""
        ArchiveEngine.innerOf(path).split('/').filter { it.isNotEmpty() }.forEach { name ->
            inner = if (inner.isEmpty()) name else "$inner/$name"
            result += BreadcrumbSegment(name, ArchiveEngine.buildPath(archive, inner))
        }
        result
    }
    else -> localBreadcrumbSegments(path)
}

private fun localBreadcrumbSegments(
    path: String,
    lastTargetOverride: String? = null
): List<BreadcrumbSegment> {
    val names = path.trim('/').split('/').filter { it.isNotEmpty() }
    var accumulated = ""
    return names.mapIndexed { index, name ->
        accumulated += "/$name"
        BreadcrumbSegment(
            label = name,
            path = if (index == names.lastIndex) lastTargetOverride ?: accumulated else accumulated
        )
    }
}
