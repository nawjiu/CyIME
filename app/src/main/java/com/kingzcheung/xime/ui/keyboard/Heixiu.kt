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

// 纯黑的身子、白眼球、黑瞳孔：和动画里一样，靠剪影和眼睛认人。
private val Ink = Color(0xFF14151A)
private val RimLight = Color(0xFF7E8AA8)
private val EyeWhite = Color(0xFFFBFBFE)
private val Pupil = Color(0xFF0A0A0E)
private val Pink = Color(0xFFFF9AA8)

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
    val radius = if (home.width > 0f) minOf(home.width, home.height) * 0.29f else 0f

    /** 键里的落脚点：键中间偏下，脚正好踩在键面上。 */
    fun anchorOf(rect: Rect): Offset = Offset(
        rect.center.x - origin.x,
        rect.center.y - origin.y + rect.height * 0.24f,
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
        squash = 0.80f
        animate(0.80f, 1f, animationSpec = spring(dampingRatio = 0.34f, stiffness = Spring.StiffnessMedium)) { v, _ -> squash = v }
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
        // 远处的键跳久一点，近处干脆一点。
        hop(target, radius * 2.0f, (150 + distance / 6f).toInt().coerceIn(150, 320))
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
            hop(anchorOf(rect), radius * 1.6f, 130)
            delay(30)
        }
        hop(anchorOf(stage.deleteRect), radius * 2.2f, 200)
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
            if (roll < 10) {
                face = HeixiuFace.SURPRISED
                delay(650)
                face = HeixiuFace.CALM
            } else if (roll < 22) {
                face = HeixiuFace.HAPPY
                delay(850)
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
            color = Color.Black.copy(alpha = 0.18f - 0.09f * air),
            topLeft = Offset(pos.x - radius * (0.95f - 0.3f * air), pos.y - radius * 0.13f),
            size = Size(radius * (1.9f - 0.6f * air), radius * 0.26f),
        )
        val scaleY = squash
        val scaleX = 1f / sqrt(scaleY.coerceAtLeast(0.4f))
        withTransform({
            translate(pos.x, pos.y)
            scale(scaleX, scaleY, Offset.Zero)
        }) {
            drawHeixiu(radius, face, blink, look, jumping)
        }
    }
}

/** 一条从粗到细的尾巴：沿二次贝塞尔撒一串圆点，末端自然收尖。 */
private fun DrawScope.taperedTail(
    x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float,
    r0: Float, r1: Float, color: Color,
) {
    val steps = 22
    for (i in steps downTo 0) {
        val t = i / steps.toFloat()
        val mt = 1f - t
        val x = mt * mt * x0 + 2f * mt * t * cx + t * t * x1
        val y = mt * mt * y0 + 2f * mt * t * cy + t * t * y1
        drawCircle(color, radius = r0 + (r1 - r0) * t, center = Offset(x, y))
    }
}

/**
 * 画嘿咻本体，脚在 (0,0)：
 * 一个圆滚滚的黑身子、两只大圆眼（白眼球 + 大瞳孔 + 双高光）、一对小三角猫耳、一根上翘的细尾巴，
 * 左边一条很淡的轮廓光，让黑身子在深色键帽上也有形状。全部是圆和三角，没有外部图片。
 */
private fun DrawScope.drawHeixiu(r: Float, face: HeixiuFace, blink: Float, look: Float, jumping: Boolean) {
    val cy = -r                 // 身体圆心
    val rx = r * 1.02f
    val ry = r

    // 尾巴（先画，根藏在身子后面）
    taperedTail(r * 0.92f, cy + r * 0.40f, r * 1.66f, cy + r * 0.06f, r * 1.30f, cy - r * 1.02f,
        r * 0.125f, r * 0.026f, Ink)

    // 两只很小的小脚
    drawOval(Ink, topLeft = Offset(-r * 0.54f, -r * 0.16f), size = Size(r * 0.44f, r * 0.20f))
    drawOval(Ink, topLeft = Offset(r * 0.10f, -r * 0.16f), size = Size(r * 0.44f, r * 0.20f))

    // 身子
    drawOval(Ink, topLeft = Offset(-rx, cy - ry), size = Size(rx * 2f, ry * 2f))

    // 耳朵：小三角猫耳，画在身子上面，尖露在头外
    listOf(-1f, 1f).forEach { side ->
        val bx = side * r * 0.44f
        val ear = Path().apply {
            moveTo(bx - side * r * 0.30f, cy - ry * 0.72f)
            lineTo(side * r * 0.44f, -r * 2.44f)
            lineTo(bx + side * r * 0.36f, cy - ry * 0.80f)
            close()
        }
        drawPath(ear, Ink)
        val inner = Path().apply {
            moveTo(bx - side * r * 0.13f, cy - ry * 0.76f)
            lineTo(side * r * 0.42f, -r * 2.20f)
            lineTo(bx + side * r * 0.18f, cy - ry * 0.78f)
            close()
        }
        drawPath(inner, RimLight.copy(alpha = 0.5f))
    }

    // 头顶一撮呆毛
    taperedTail(r * 0.02f, cy - ry * 0.96f, r * 0.22f, -r * 2.30f, r * 0.40f, -r * 2.06f,
        r * 0.070f, r * 0.020f, Ink)

    // 轮廓光：左上一条很淡的弧，把黑身子从深色键帽里托出来
    drawArc(
        color = RimLight.copy(alpha = 0.34f),
        startAngle = 190.8f,
        sweepAngle = 108f,
        useCenter = false,
        topLeft = Offset(-rx * 0.985f, cy - ry * 0.985f),
        size = Size(rx * 1.97f, ry * 1.97f),
        style = Stroke(width = r * 0.045f, cap = StrokeCap.Round),
    )

    // 小爪子：跳起来时举高
    val armY = if (jumping) cy - r * 0.72f else cy + r * 0.16f
    val armTilt = if (jumping) -48f else 20f
    listOf(-1f, 1f).forEach { side ->
        val armCx = side * r * (if (jumping) 1.04f else 0.98f)
        rotate(armTilt * side, pivot = Offset(armCx, armY)) {
            drawOval(
                color = Ink,
                topLeft = Offset(armCx - r * 0.14f, armY - r * 0.22f),
                size = Size(r * 0.28f, r * 0.44f),
            )
        }
    }

    // 眼睛：大圆眼
    val eyeR = r * 0.295f
    val eyeX = r * 0.345f
    val eyeY = cy + r * 0.03f
    val closed = face == HeixiuFace.HAPPY || blink > 0.6f
    listOf(-1f, 1f).forEach { side ->
        val ex = side * eyeX
        if (closed) {
            // 闭眼：一条白色的小弧
            val cr = eyeR * 0.74f
            drawArc(
                color = EyeWhite,
                startAngle = 208.8f,
                sweepAngle = 122.4f,
                useCenter = false,
                topLeft = Offset(ex - cr, eyeY + eyeR * 0.42f - cr),
                size = Size(cr * 2f, cr * 2f),
                style = Stroke(width = r * 0.075f, cap = StrokeCap.Round),
            )
        } else {
            val er = eyeR * if (face == HeixiuFace.SURPRISED) 1.1f else 1f
            drawCircle(EyeWhite, radius = er, center = Offset(ex, eyeY))
            val pr = er * if (face == HeixiuFace.SURPRISED) 0.5f else 0.74f
            val px = ex + look * er * 0.28f
            val py = eyeY + er * 0.05f
            drawCircle(Pupil, radius = pr, center = Offset(px, py))
            drawCircle(Color.White, radius = er * 0.25f, center = Offset(px - pr * 0.32f, py - pr * 0.36f))
            drawCircle(Color.White.copy(alpha = 0.66f), radius = er * 0.11f, center = Offset(px + pr * 0.34f, py + pr * 0.32f))
        }
    }

    // 嘴：平时不画，只在有表情时露一点
    if (face == HeixiuFace.HAPPY) {
        drawArc(
            color = Pink,
            startAngle = 21.6f,
            sweepAngle = 136.8f,
            useCenter = false,
            topLeft = Offset(-r * 0.12f, cy + r * 0.38f),
            size = Size(r * 0.24f, r * 0.24f),
            style = Stroke(width = r * 0.055f, cap = StrokeCap.Round),
        )
        listOf(-1f, 1f).forEach { side ->
            drawOval(
                color = Pink.copy(alpha = 0.26f),
                topLeft = Offset(side * r * 0.68f - r * 0.15f, cy + r * 0.275f),
                size = Size(r * 0.30f, r * 0.17f),
            )
        }
    } else if (face == HeixiuFace.SURPRISED) {
        drawOval(
            color = Pink,
            topLeft = Offset(-r * 0.085f, cy + r * 0.405f),
            size = Size(r * 0.17f, r * 0.23f),
        )
    }
}
