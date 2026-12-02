package com.kingzcheung.xime.ui.keyboard

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.kingzcheung.xime.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 删除键上的小黑。
 *
 * 「伸手去按」照 KuroCat（qianyiai/KuroCat，MIT）里猫爪按键盘那套来：头/爪子不是逐帧播时间轴，
 * 而是一个连续量——按下时快速追到键位上，松手按更慢的曲线收回（原实现用 `1 - exp(-42·dt)` 追键位、
 * 松手 0.13s 后回 idle）。这里换算成 Compose 的 Animatable，手感一样，静止时不再请求帧。
 *
 * 头部朝向用动作表第 9 行那条**连续的**转头动画（5 帧，正面 → 侧脸），按转向量取整取帧：
 * 帧本来就连着，所以是一格一格转过去，而不是几帧不相干的姿势硬切。
 */
private const val FRAME_IDLE = 0
private const val FRAME_HALF = 1
private const val FRAME_SHUT = 2
/** 转头第 1 帧在帧表里的下标；转向量 1..5 依次对应 3..7。 */
private const val FRAME_TURN1 = 3

private val CAT_FRAME_RES = intArrayOf(
    R.drawable.cat_del_idle,
    R.drawable.cat_del_half,
    R.drawable.cat_del_shut,
    R.drawable.cat_del_turn1,
    R.drawable.cat_del_turn2,
    R.drawable.cat_del_turn3,
    R.drawable.cat_del_turn4,
    R.drawable.cat_del_turn5,
)

/** 解码一次就留着：键盘每次重组都重新解八张图太浪费。 */
private var catFrames: List<ImageBitmap>? = null

@Composable
private fun rememberCatFrames(): List<ImageBitmap> {
    val resources = LocalContext.current.resources
    return remember(resources) {
        catFrames ?: CAT_FRAME_RES.map { id ->
            BitmapFactory.decodeResource(resources, id).asImageBitmap()
        }.also { catFrames = it }
    }
}

/**
 * @param pressed 键正被按住（长按连删、左右滑删字时也是按住）。
 */
@Composable
internal fun CatDeleteKeyMascot(pressed: Boolean, modifier: Modifier = Modifier) {
    val frames = rememberCatFrames()
    // 转向量：0 待机，1..5 头越转越过去（取整成帧）。
    val turn = remember { Animatable(0f) }
    // 探身量：0 坐直，1 整只往前下方压到键上。
    val reach = remember { Animatable(0f) }
    // 连按时一起一伏。
    val bob = remember { Animatable(0f) }
    // -1 不眨眼；否则是眨眼/打盹时盖上去的那一帧。
    var blinkFrame by remember { mutableIntStateOf(-1) }
    val pressedNow by rememberUpdatedState(pressed)

    LaunchedEffect(pressed) {
        if (pressed) {
            launch { reach.animateTo(1f, tween(90, easing = FastOutSlowInEasing)) }
            launch { turn.animateTo(4.6f, tween(170, easing = FastOutSlowInEasing)) }
            // 一直按着：爪子一下一下地点，头跟着轻轻点。
            while (isActive) {
                delay(150)
                val next = if (bob.value < 0.5f) 1f else 0f
                launch { bob.animateTo(next, tween(120)) }
                launch { turn.animateTo(if (next > 0.5f) 4.9f else 4.3f, tween(120)) }
            }
        } else {
            launch { reach.animateTo(0f, tween(260, easing = FastOutSlowInEasing)) }
            launch { turn.animateTo(0f, tween(230, easing = FastOutSlowInEasing)) }
            launch { bob.animateTo(0f, tween(120)) }
        }
    }

    // 待机：眨眼、偶尔扭头看一眼，久不按会打盹。按下时这套让位给「看键」。
    LaunchedEffect(Unit) {
        var cycle = 0
        while (isActive) {
            delay(2_400L + Random.nextLong(0, 1_600))
            if (pressedNow || turn.value > 0.35f) continue
            cycle++
            if (cycle % 5 == 0) {
                // 打盹：闭眼前先半眯一下。
                blinkFrame = FRAME_HALF
                delay(70)
                if (pressedNow) { blinkFrame = -1; continue }
                blinkFrame = FRAME_SHUT
                delay(2_200)
            } else {
                blinkFrame = FRAME_HALF
                delay(55)
                if (pressedNow) { blinkFrame = -1; continue }
                blinkFrame = FRAME_SHUT
                delay(110)
                blinkFrame = FRAME_HALF
                delay(55)
            }
            blinkFrame = -1
        }
    }

    val t = turn.value.coerceIn(0f, 5f)
    // 0 待机；1..5 依次取转头那 5 帧。
    val turnIndex = t.roundToInt()
    val frameIndex = if (turnIndex <= 0) FRAME_IDLE else FRAME_TURN1 + (turnIndex - 1)
    val blinking = blinkFrame >= 0 && t < 0.35f
    val r = reach.value

    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val ref = frames[FRAME_IDLE]
        var drawH = size.height * 0.86f
        var drawW = drawH * ref.width / ref.height
        val maxW = size.width * 0.92f
        if (drawW > maxW) {
            drawW = maxW
            drawH = drawW * ref.height / ref.width
        }
        // 探身时整只往键的方向（右下）压过去一点，再轻微下蹲。
        val squash = 1f - r * 0.035f + bob.value * 0.012f
        val cx = size.width / 2f + r * size.width * 0.03f
        val bottom = size.height - size.height * 0.04f + r * size.height * 0.015f
        val top = bottom - drawH * squash
        val left = cx - drawW / 2f

        // 键帽深色时给小黑白描一圈很淡的亮底，免得糊成一块。
        val haloR = drawW * 0.62f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.15f), Color.Transparent),
                center = Offset(cx, top + drawH * 0.55f),
                radius = haloR,
            ),
            radius = haloR,
            center = Offset(cx, top + drawH * 0.55f),
        )

        val image = frames[if (blinking) blinkFrame else frameIndex]
        withTransform({
            rotate(degrees = r * 2.5f, pivot = Offset(cx, bottom))
        }) {
            drawImage(
                image = image,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(drawW.roundToInt(), (drawH * squash).roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}
