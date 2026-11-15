package com.freefile.ui.media

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged

/**
 * 缩放/平移手势，与外层横向翻页（HorizontalPager）共存。
 *
 * 关键差异：Compose 自带 [androidx.compose.foundation.gestures.detectTransformGestures]
 * 只要超过触摸阈值就消费事件，即使当前是 1 倍缩放，导致外层 Pager 永远收不到横向拖动、
 * 无法左右切换媒体。这里改为：
 * - 未放大且单指：**不消费**，事件交给外层 Pager 翻页；
 * - 已放大或双指：消费事件，用于缩放/平移画面（已放大时不再误触发翻页）。
 *
 * @param scale 当前缩放倍数
 * @param onZoomPan 缩放增量与平移增量回调
 */
fun Modifier.zoomPanGestures(
    scale: () -> Float,
    onZoomPan: (zoom: Float, pan: Offset) -> Unit
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        // 不要求 down 未被消费，避免与外层 Pager / 点击手势互相吞掉
        awaitFirstDown(requireUnconsumed = false)
        while (true) {
            val event = awaitPointerEvent()
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount == 0) break

            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            // 已放大或双指才接管手势，否则放行给 Pager
            if (pressedCount > 1 || zoom != 1f || scale() > 1f) {
                onZoomPan(zoom, pan)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    }
}
