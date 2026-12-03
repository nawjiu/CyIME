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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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

/** 嘿咻跳跃速度（0.6~2 倍）的偏好键，设置里的滑块写它，键盘重读后立刻按新速度跳。 */
const val HEIXIU_JUMP_SPEED_KEY = "heixiu_jump_speed"

/** 停手多久回删除键（用户要求 1 秒）。 */
private const val IDLE_RETURN_MS = 1000L

/** 记住最后踩过的几个键（只用于判断站在哪个键上），太长的队不记。 */
private const val MAX_TRAIL = 12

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
private val Cream = Color(0xFFFBFBFB)
private val EarGreen = Color(0xFFCDEB3B)
private val MouthBlue = Color(0xFF7CD8F0)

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
    // 猫头身子：宽 2.06R、高 2.10R（含耳朵），按删除键的宽高各取一份，键窄键矮都不溢出。
    val radius = if (home.width > 0f) minOf(home.width * 0.43f, home.height * 0.40f) else 0f
    // 跳跃速度（设置里的滑块，0.6~2 倍）：所有起跳、回位的时长都按它缩放。
    val speed = LocalKeyboardInputPreferences.current.heixiuJumpSpeed.coerceIn(0.6f, 2f)
    fun duration(base: Int) = (base / speed).toInt().coerceAtLeast(60)

    /** 键里的落脚点：整个猫头在键里垂直居中，耳朵顶到键的上沿。 */
    fun anchorOf(rect: Rect): Offset = Offset(
        rect.center.x - origin.x,
        rect.center.y - origin.y + radius * 1.00f,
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
        hop(target, radius * 1.9f, duration((150 + distance / 6f).toInt().coerceIn(150, 320)))
    }

    // 停手 1 秒：回家。
    LaunchedEffect(stage.pressSeq) {
        if (stage.pressSeq == 0) return@LaunchedEffect
        delay(IDLE_RETURN_MS)
        stage.requestHome()
    }

    // 回家：从最后站着的那个键直接跳回删除键，不沿路倒踩。
    LaunchedEffect(stage.homeSeq) {
        if (stage.homeSeq == 0 || !ready) return@LaunchedEffect
        val distance = (anchorOf(stage.deleteRect) - currentPosition()).getDistance()
        hop(anchorOf(stage.deleteRect), radius * 2.1f, duration((170 + distance / 5f).toInt().coerceIn(170, 320)))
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
            topLeft = Offset(pos.x - radius * (0.92f - 0.25f * air), pos.y - radius * 0.09f),
            size = Size(radius * (1.84f - 0.5f * air), radius * 0.20f),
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
    val k = r

    // 身子：猫头轮廓——宽圆底、两侧脸颊鼓出来、头顶两耳之间是浅弧，耳朵长在外角（不是正圆）
    val body = Path().apply {
        moveTo(-k * 0.86f, -k * 0.14f)
        cubicTo(-k * 0.46f, k * 0.05f, k * 0.46f, k * 0.05f, k * 0.86f, -k * 0.14f)
        cubicTo(k * 1.03f, -k * 0.30f, k * 1.06f, -k * 0.78f, k * 1.00f, -k * 1.12f)
        cubicTo(k * 0.99f, -k * 1.26f, k * 0.97f, -k * 1.38f, k * 0.96f, -k * 1.44f)
        lineTo(k * 0.93f, -k * 2.10f)
        lineTo(k * 0.44f, -k * 1.66f)
        cubicTo(k * 0.24f, -k * 1.76f, -k * 0.24f, -k * 1.76f, -k * 0.44f, -k * 1.66f)
        lineTo(-k * 0.93f, -k * 2.10f)
        lineTo(-k * 0.96f, -k * 1.44f)
        cubicTo(-k * 0.97f, -k * 1.38f, -k * 0.99f, -k * 1.26f, -k * 1.00f, -k * 1.12f)
        cubicTo(-k * 1.06f, -k * 0.78f, -k * 1.03f, -k * 0.30f, -k * 0.86f, -k * 0.14f)
        close()
    }
    drawPath(body, Ink)

    // 内耳：荧光绿三角
    listOf(-1f, 1f).forEach { side ->
        val inner = Path().apply {
            moveTo(side * k * 0.50f, -k * 1.56f)
            lineTo(side * k * 0.90f, -k * 2.02f)
            lineTo(side * k * 0.88f, -k * 1.50f)
            close()
        }
        drawPath(inner, EarGreen)
    }

    // 眼睛：巨大，厚白眼白 + 大黑瞳
    val eyeR = k * 0.42f
    val eyeX = k * 0.455f
    val eyeY = -k * 1.02f
    val closed = face == HeixiuFace.HAPPY || blink > 0.6f
    listOf(-1f, 1f).forEach { side ->
        val ex = side * eyeX
        if (closed) {
            // 眯眼：一条压得很平的白色弧
            val cr = eyeR * 0.92f
            drawArc(
                color = Cream,
                startAngle = 201f,
                sweepAngle = 138f,
                useCenter = false,
                topLeft = Offset(ex - cr, eyeY + eyeR * 0.28f - cr),
                size = Size(cr * 2f, cr * 2f),
                style = Stroke(width = k * 0.085f, cap = StrokeCap.Round),
            )
        } else {
            val s = if (face == HeixiuFace.SURPRISED) 1.02f else 1f
            drawCircle(Cream, radius = eyeR * s, center = Offset(ex, eyeY))
            val pr = eyeR * if (face == HeixiuFace.SURPRISED) 0.44f else 0.57f
            drawCircle(Ink, radius = pr, center = Offset(ex + look * eyeR * 0.16f, eyeY + eyeR * 0.02f))
        }
    }

    // 嘴：平时没有，只在做表情时出现的天蓝倒三角（顶角约 45°）
    if (face != HeixiuFace.CALM) {
        val my = -k * 0.62f
        val mw = k * 0.16f
        val mh = k * 0.38f
        val mouth = Path().apply {
            moveTo(-mw, my)
            lineTo(mw, my)
            lineTo(0f, my + mh)
            close()
        }
        drawPath(mouth, MouthBlue)
    }
}
