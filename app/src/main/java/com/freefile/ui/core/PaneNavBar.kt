package com.freefile.ui.core

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.freefile.R

/**
 * 窗格底部导航栏：后退 / 前进 / 面包屑 / 上级 / 跳转。
 *
 * 只保留导航能力，文件操作已迁移到顶栏「更多」菜单与多选上下文操作栏。
 */
@Composable
fun PaneNavBar(
    canBack: Boolean,
    canForward: Boolean,
    path: String,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onUp: () -> Unit,
    onJump: () -> Unit,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, enabled = canBack) {
                Icon(
                    Icons.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.go_back),
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onForward, enabled = canForward) {
                Icon(
                    Icons.Rounded.ArrowForward,
                    contentDescription = stringResource(R.string.go_forward),
                    modifier = Modifier.size(20.dp)
                )
            }
            Breadcrumb(
                path = path,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 2.dp),
                onNavigate = onNavigate
            )
            IconButton(onClick = onUp) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = stringResource(R.string.go_up),
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onJump) {
                Icon(
                    Icons.Rounded.CenterFocusWeak,
                    contentDescription = stringResource(R.string.jump_to_path),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
