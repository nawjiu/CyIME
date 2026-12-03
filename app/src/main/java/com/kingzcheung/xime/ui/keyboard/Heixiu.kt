package com.kingzcheung.xime.ui.keyboard

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 「嘿咻替删除键」（默认关）：删除键上的箭头换成罗小黑里的嘿咻。
 *
 * 它平时站在删除键上眨眼、做表情；按任意键就跳到刚按过的那个键上踩住，一直按就一直按顺序跳过去；
 * 停手 1 秒后沿踩过的键跳回删除键，继续蹲在那儿。开关只是个显示层：删除、上滑清空、下滑撤回
 * 都还是原来那个删除键，一个字都没改。
 *
 * 整层只在一个地方画（[KeyboardView] 的键盘层里），键的位置由键自己上报（[HeixiuStage.onKeyPressed]），
 * 所以 26 键、14 键、九键、符号页按键都会跳；删除键的位置由删除键自己上报（[HeixiuStage.deleteRect]）。
 */
const val HEIXIU_BACKSPACE_KEY = "heixiu_backspace"

/** 停手多久回删除键（用户要求 1 秒）。 */
private const val IDLE_RETURN_MS = 1000L

/** 记住最后踩过的几个键：回删除键时按原路倒着踩回去，太长的队不记。 */
private const val MAX_TRAIL = 12

/** 回位时最多倒踩几个键，再多就直接跳回删除键，别让人等太久。 */
private const val MAX_WALK_BACK = 2

@Stable
class HeixiuStage {
    /** 这一层（整块键盘）在窗口里的位置；键的位置都是窗口坐标，画的时候减掉它。 */
    var overlayRect by mutableStateOf(Rect.Zero)
    /** 删除键在窗口里的位置：嘿咻的家。 */
    var deleteRect by mutableStateOf(Rect.Zero)
    /** 每按一个键 +1：跳过去，同时重新起「1 秒没按就回家」的计时。 */
    var pressSeq by mutableStateOf(0)
        private set
    /** 每次要求回家 +1。 */
    var homeSeq by mutableStateOf(0)
        private set
    /** 站在删除键上：这时删除键的箭头淡出，让位给嘿咻。 */
    var isHome by mutableStateOf(true)
        private set
    internal val trail = mutableStateListOf<Rect>()

    fun onKeyPressed(rect: Rect) {
        if (rect.width <= 0f || rect.height <= 0f) return
        // 按的是删除键本身：不跳到别处，原地蹦一下（它本来就在家）。
        if (deleteRect.width > 0f && (rect.center - deleteRect.center).getDistance() < 2f) {
            requestHome()
            return
        }
        trail.add(rect)
        while (trail.size > MAX_TRAIL) trail.removeAt(0)
        isHome = false
        pressSeq++
    }

    fun requestHome() {
        if (deleteRect.width > 0f) homeSeq++
    }

    fun arrivedHome() {
        isHome = true
    }
}

val LocalHeixiuStage = compositionLocalOf<HeixiuStage?> { null }

/** 开关关着时返回 null：键盘里所有上报都变成空操作，一个像素都不画。 */
@Composable
fun rememberHeixiuStage(enabled: Boolean): HeixiuStage? {
    // 跟着开关重建：关掉再打开时不会带着上一轮的落脚点和路线。
    val stage = remember(enabled) { HeixiuStage() }
    return if (enabled) stage else null
}

private enum class HeixiuFace { CALM, HAPPY, SURPRISED }

// 纯黑的团子、奶油色的大圆眼、蓝舌头：照动画里的黑咻来，没有尾巴、没有高光。
private val Ink = Color(0xFF0E0F12)
private val Cream = Color(0xFFF6F2D8)
private val Tongue = Color(0xFF4FD6CE)

/**
 * 嘿咻。整层铺在键盘上，位置与尺寸都由删除键的矩形推出来，键多大它就多大。
 */
@Composable
fun HeixiuOverlay(stage: HeixiuStage, modifier: Modifier = Modifier) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    var from by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Offset.Zero) }
    var progress by remember { mutableStateOf(1f) }
    var hopLift by remember { mutableStateOf(0f) }
    var squash by remember { mutableStateOf(1f) }
    var face by remember { mutableStateOf(HeixiuFace.CALM) }
    var blink by remember { mutableStateOf(0f) }
    var look by remember { mutableStateOf(0f) }
    var jumping by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }

    val home = stage.deleteRect
    // 身宽 2.1R、身高 1.52R：矮胖的团子，按删除键的宽高取一个都放得下的 R。
    val radius = if (home.width > 0f) minOf(home.width * 0.40f, home.height * 0.52f) else 0f

    /** 键里的落脚点：键中间偏下，扁平的身子正好坐在键面上。 */
    fun anchorOf(rect: Rect): Offset = Offset(
        rect.center.x - origin.x,
        rect.center.y - origin.y + rect.height * 0.12f,
    )

    fun currentPosition(): Offset {
        val p = progress.coerceIn(0f, 1f)
        val x = from.x + (to.x - from.x) * p
        val y = from.y + (to.y - from.y) * p - sin(PI.toFloat() * p) * hopLift
        return Offset(x, y)
    }

    fun snapHome() {
        if (home.width <= 0f) return
        val a = anchorOf(home)
        from = a
        to = a
        progress = 1f
        hopLift = 0f
        ready = true
    }

    /** 跳一段抛物线：起跳前先把现在的（可能跳到一半的）位置当成起点，落地时压一下。 */
    suspend fun hop(target: Offset, lift: Float, durationMs: Int) {
        from = currentPosition()
        to = target
        hopLift = lift
        progress = 0f
        squash = 1f
        jumping = true
        face = HeixiuFace.HAPPY
        look = 0f
        animate(0f, 1f, animationSpec = tween(durationMs, easing = FastOutSlowInEasing)) { v, _ -> progress = v }
        progress = 1f
        from = target
        to = target
        jumping = false
        squash = 0.82f
        animate(0.82f, 1f, animationSpec = spring(dampingRatio = 0.36f, stiffness = Spring.StiffnessMedium)) { v, _ -> squash = v }
        face = HeixiuFace.CALM
    }

    // 删除键第一次报出位置：先蹲到删除键上。
    LaunchedEffect(home, origin) {
        if (!ready && home.width > 0f && origin != Offset.Zero) snapHome()
    }

    // 按了键：跳过去踩住。
    LaunchedEffect(stage.pressSeq) {
        if (stage.pressSeq == 0) return@LaunchedEffect
        if (!ready) snapHome()
        if (!ready) return@LaunchedEffect
        val rect = stage.trail.lastOrNull() ?: stage.deleteRect
        val target = anchorOf(rect)
        val distance = (target - currentPosition()).getDistance()
        hop(target, radius * 1.9f, (150 + distance / 6f).toInt().coerceIn(150, 320))
    }

    // 停手 1 秒：回家。
    LaunchedEffect(stage.pressSeq) {
        if (stage.pressSeq == 0) return@LaunchedEffect
        delay(IDLE_RETURN_MS)
        stage.requestHome()
    }

    // 回家：沿踩过的键倒着踩回去，最后落回删除键。
    LaunchedEffect(stage.homeSeq) {
        if (stage.homeSeq == 0 || !ready) return@LaunchedEffect
        val back = stage.trail.dropLast(1).takeLast(MAX_WALK_BACK).reversed()
        for (rect in back) {
            hop(anchorOf(rect), radius * 1.5f, 130)
            delay(30)
        }
        hop(anchorOf(stage.deleteRect), radius * 2.0f, 200)
        stage.arrivedHome()
        face = HeixiuFace.CALM
        stage.trail.clear()
    }

    // 蹲在删除键上时的小动作：眨眼、左右看、偶尔做个表情。
    LaunchedEffect(stage.isHome) {
        while (true) {
            delay(Random.nextLong(1400, 3400))
            if (!stage.isHome || jumping) {
                look = 0f
                continue
            }
            look = when (Random.nextInt(100)) {
                in 0..17 -> -0.7f
                in 18..35 -> 0.7f
                else -> 0f
            }
            animate(0f, 1f, animationSpec = tween(90)) { v, _ -> blink = v }
            animate(1f, 0f, animationSpec = tween(140)) { v, _ -> blink = v }
            if (!stage.isHome || jumping) continue
            val roll = Random.nextInt(100)
            if (roll < 8) {
                face = HeixiuFace.SURPRISED
                delay(650)
                face = HeixiuFace.CALM
            } else if (roll < 30) {
                // 吐一下蓝舌头
                face = HeixiuFace.HAPPY
                delay(900)
                face = HeixiuFace.CALM
            }
        }
    }

    Canvas(
        modifier = modifier.onGloballyPositioned {
            val rect = it.boundsInRoot()
            origin = rect.topLeft
            stage.overlayRect = rect
        },
    ) {
        if (!ready || radius <= 0f) return@Canvas
        val pos = currentPosition()
        // 地面影子：跳在空中时收小、变淡。
        val air = sin(PI.toFloat() * progress.coerceIn(0f, 1f))
        drawOval(
            color = Color.Black.copy(alpha = 0.20f - 0.10f * air),
            topLeft = Offset(pos.x - radius * (1.05f - 0.3f * air), pos.y - radius * 0.10f),
            size = Size(radius * (2.1f - 0.6f * air), radius * 0.22f),
        )
        val scaleY = squash
        val scaleX = 1f / sqrt(scaleY.coerceAtLeast(0.4f))
        withTransform({
            translate(pos.x, pos.y)
            scale(scaleX, scaleY, Offset.Zero)
        }) {
            drawHeixiu(radius, face, blink, look)
        }
    }
}

/**
 * 画嘿咻本体，脚底在 (0,0)：
 * 一张扁扁的黑团子脸 —— 上面圆、底下平，头顶两只小尖耳，两只超大的奶油色圆眼（厚眼白 + 大黑瞳），
 * 开心时吐一小点蓝舌头。动画里的黑咻没有尾巴、没有高光，这里也都不画。
 */
private fun DrawScope.drawHeixiu(r: Float, face: HeixiuFace, blink: Float, look: Float) {
    val h = r * 1.52f
    val w = r * 2.10f

    // 身体：上圆下平
    val body = Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(-w / 2f, -h, w / 2f, 0f),
                topLeft = CornerRadius(h * 0.40f),
                topRight = CornerRadius(h * 0.40f),
                bottomRight = CornerRadius(h * 0.14f),
                bottomLeft = CornerRadius(h * 0.14f),
            ),
        )
    }
    drawPath(body, Ink)

    // 耳朵：头顶两侧的小尖耳
    listOf(-1f, 1f).forEach { side ->
        val ear = Path().apply {
            moveTo(side * r * 0.34f, -h + r * 0.30f)
            lineTo(side * r * 0.66f, -h - r * 0.28f)
            lineTo(side * r * 0.90f, -h + r * 0.36f)
            close()
        }
        drawPath(ear, Ink)
    }

    // 眼睛：大圆眼，厚奶油色眼白 + 大黑瞳
    val eyeR = r * 0.355f
    val eyeX = r * 0.365f
    val eyeY = -h * 0.45f
    val closed = face == HeixiuFace.HAPPY || blink > 0.6f
    listOf(-1f, 1f).forEach { side ->
        val ex = side * eyeX
        if (closed) {
            val cr = eyeR * 0.80f
            drawArc(
                color = Cream,
                startAngle = 198f,
                sweepAngle = 144f,
                useCenter = false,
                topLeft = Offset(ex - cr, eyeY - cr),
                size = Size(cr * 2f, cr * 2f),
                style = Stroke(width = r * 0.10f, cap = StrokeCap.Round),
            )
        } else {
            val k = if (face == HeixiuFace.SURPRISED) 1.04f else 1f
            drawCircle(Cream, radius = eyeR * k, center = Offset(ex, eyeY))
            val pr = eyeR * if (face == HeixiuFace.SURPRISED) 0.52f else 0.66f
            drawCircle(Ink, radius = pr, center = Offset(ex + look * eyeR * 0.20f, eyeY + eyeR * 0.03f))
        }
    }

    // 蓝舌头：只在开心时露一点
    if (face == HeixiuFace.HAPPY) {
        val ty = -h * 0.13f
        val tongue = Path().apply {
            moveTo(-r * 0.11f, ty - r * 0.16f)
            lineTo(0f, ty + r * 0.10f)
            lineTo(r * 0.11f, ty - r * 0.16f)
            close()
        }
        drawPath(tongue, Tongue)
    }
}
