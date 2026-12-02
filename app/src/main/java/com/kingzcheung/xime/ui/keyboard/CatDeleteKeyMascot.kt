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
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 删除键上的小黑。
 *
 * 「伸手去按」照 KuroCat（qianyiai/KuroCat，MIT）那套来：爪子不是逐帧翻图，而是一个
 * 连续合上的「探身量」——按下时快速追到按键上，松手慢慢收回去，头再跟着爪子转过去
 * （原实现里 poke 模式用 1-exp(-42dt) 追键位、头部另起一条更慢的跟随），这里换算成
 * Compose 的 Animatable 时间曲线，落脚手感一样，静止时不占帧。
 *
 * 头部的朝向用动作表里原生的转头序列做淡入淡出：turn 是 0~4 的连续量，相邻两帧按
 * 小数部分混合，所以转过头不会「一格一格跳」，也不会因为某帧略歪而接不上。
 */
private const val FRAME_IDLE = 0
private const val FRAME_LOOK1 = 1
private const val FRAME_LOOK2 = 2
private const val FRAME_LOOK3 = 3
private const val FRAME_LOOK4 = 4
private const val FRAME_HALF = 5
private const val FRAME_SHUT = 6

private val CAT_FRAME_RES = intArrayOf(
    R.drawable.cat_del_idle,
    R.drawable.cat_del_look1,
    R.drawable.cat_del_look2,
    R.drawable.cat_del_look3,
    R.drawable.cat_del_look4,
    R.drawable.cat_del_half,
    R.drawable.cat_del_shut,
)

/** 解码一次就留着：键盘每次重组都重新解七张图太浪费。 */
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
    // 0 = 待机，1..4 = 头越转越过去；按下时追到 3.35 左右（几乎侧脸看着键）。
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
            launch { reach.animateTo(1f, tween(85, easing = FastOutSlowInEasing)) }
            launch { turn.animateTo(3.35f, tween(120, easing = FastOutSlowInEasing)) }
            // 一直按着：爪子一下一下地点，头跟着轻轻点。
            while (isActive) {
                delay(150)
                val next = if (bob.value < 0.5f) 1f else 0f
                launch { bob.animateTo(next, tween(110)) }
                launch { turn.animateTo(if (next > 0.5f) 3.6f else 3.2f, tween(110)) }
            }
        } else {
            launch { reach.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
            launch { turn.animateTo(0f, tween(220, easing = FastOutSlowInEasing)) }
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

    val t = turn.value.coerceIn(0f, 4f)
    val i0 = floor(t).toInt().coerceIn(0, 3)
    val blend = (t - i0).coerceIn(0f, 1f)
    val blinking = blinkFrame >= 0 && t < 0.4f
    val r = reach.value

    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        var drawH = size.height * 0.95f
        var drawW = drawH * frames[0].width / frames[0].height
        val maxW = size.width * 0.95f
        if (drawW > maxW) {
            drawW = maxW
            drawH = drawW * frames[0].height / frames[0].width
        }
        // 探身时整只往键的方向（右下）压过去一点，再轻微下蹲。
        val squash = 1f - r * 0.035f + bob.value * 0.012f
        val cx = size.width / 2f + r * size.width * 0.045f
        val bottom = size.height - size.height * 0.02f + r * size.height * 0.015f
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

        withTransform({
            rotate(degrees = r * 3.5f, pivot = Offset(cx, bottom))
        }) {
            fun draw(idx: Int, alpha: Float) {
                if (alpha <= 0.004f) return
                drawImage(
                    image = frames[idx],
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(drawW.roundToInt(), (drawH * squash).roundToInt()),
                    alpha = alpha.coerceIn(0f, 1f),
                    filterQuality = FilterQuality.Medium,
                )
            }
            when {
                blinking -> draw(blinkFrame, 1f)
                blend <= 0.002f -> draw(i0, 1f)
                else -> {
                    // 相邻两帧按小数部分叠在一起，转头是连续的，不会一格一格跳。
                    draw(i0, 1f - blend)
                    draw(i0 + 1, blend)
                }
            }
        }
    }
}
