package subflow.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private fun LazyListState.scrollFraction(): Float {
    val last = (layoutInfo.totalItemsCount - layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
    return if (!canScrollForward && canScrollBackward) 1f
    else (firstVisibleItemIndex.toFloat() / last).coerceIn(0f, 1f)
}

@Composable
internal fun PreviewScrollbar(state: LazyListState, modifier: Modifier = Modifier) {
    if (!state.canScrollForward && !state.canScrollBackward) return
    val thumb = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    fun seek(fraction: Float) {
        val total = state.layoutInfo.totalItemsCount
        if (total > 0) {
            state.requestScrollToItem((fraction.coerceIn(0f, 1f) * (total - 1)).roundToInt())
        }
    }
    Canvas(modifier
        .semantics {
            contentDescription = "Desplazar subtítulos"
            progressBarRangeInfo = ProgressBarRangeInfo(state.scrollFraction(), 0f..1f)
            setProgress { seek(it); true }
        }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown()
                fun seekAt(y: Float) = seek(y / size.height.coerceAtLeast(1))
                down.consume()
                seekAt(down.position.y)
                do {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    seekAt(change.position.y)
                    change.consume()
                } while (true)
            }
        }) {
        val width = 6.dp.toPx()
        val left = (size.width - width) / 2
        val corner = CornerRadius(width / 2)
        val visible = state.layoutInfo.visibleItemsInfo.size
        val total = state.layoutInfo.totalItemsCount.coerceAtLeast(1)
        val height = (size.height * visible / total).coerceIn(28.dp.toPx().coerceAtMost(size.height), size.height)
        drawRoundRect(track, Offset(left, 0f), Size(width, size.height), corner)
        drawRoundRect(thumb, Offset(left, (size.height - height) * state.scrollFraction()), Size(width, height), corner)
    }
}
