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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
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
 * 整层只在一个地方画（[KeyboardLayoutScreen]），键的位置由键自己上报（[HeixiuStage.onKeyPressed]），
 * 所以 26 键、14 键、九键、符号页按键都会跳；删除键的位置由删除键自己上报（[HeixiuStage.deleteRect]）。
 */
const val HEIXIU_BACKSPACE_KEY = "heixiu_backspace"

/** 停手多久回删除键（用户要求 1 秒）。 */
private const val IDLE_RETURN_MS = 1000L

/** 记住最后踩过的几个键：回删除键时按原路倒着踩回去，太长的队不记。 */
private const val MAX_TRAIL = 12

/** 回位时最多倒踩几个键，再多就直接跳回删除键，别让人等太久。 */
private const val MAX_WALK_BACK = 3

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

private val Body = Color(0xFF1B1D25)
private val BodyLight = Color(0xFF3A3F4E)
private val Inner = Color(0xFF515768)
private val EyeWhite = Color(0xFFFAFAFF)
private val Pupil = Color(0xFF0C0D12)
private val Blush = Color(0xFFFF8398)
private val Mouth = Color(0xFFFFB0BE)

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
    val radius = if (home.width > 0f) minOf(home.width, home.height) * 0.32f else 0f

    /** 键里的落脚点：键中间偏下一点，脚正好踩在键面上。 */
    fun anchorOf(rect: Rect): Offset = Offset(
        rect.center.x - origin.x,
        rect.center.y - origin.y + rect.height * 0.16f,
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

    /** 跳一段抛物线：起跳前先把现在的（可能跳到一半的）位置当成起点，跳过去落下时压一下。 */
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
        // 落地：先压扁再弹回来。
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
            hop(anchorOf(rect), radius * 1.6f, 150)
            delay(30)
        }
        hop(anchorOf(stage.deleteRect), radius * 2.2f, 220)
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
            color = Color.Black.copy(alpha = 0.16f - 0.08f * air),
            topLeft = Offset(pos.x - radius * (0.85f - 0.25f * air), pos.y - radius * 0.14f),
            size = Size(radius * (1.7f - 0.5f * air), radius * 0.28f),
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

/**
 * 画嘿咻本体：一团黑毛球、两只大眼、小耳朵、小爪子，脚在 (0,0)。
 * 全部用圆/椭圆/弧拼出来，没有外部图片，任何密度、任何主题下都一样。
 */
private fun DrawScope.drawHeixiu(r: Float, face: HeixiuFace, blink: Float, look: Float, jumping: Boolean) {
    val bodyCy = -r * 0.98f

    // 脚（先画，藏在身体底下，只露出脚尖）
    drawOval(Body, topLeft = Offset(-r * 0.60f, -r * 0.20f), size = Size(r * 0.46f, r * 0.30f))
    drawOval(Body, topLeft = Offset(r * 0.14f, -r * 0.20f), size = Size(r * 0.46f, r * 0.30f))

    // 尾巴：后面一串越来越小的球
    drawCircle(Body, radius = r * 0.21f, center = Offset(r * 1.06f, bodyCy + r * 0.52f))
    drawCircle(Body, radius = r * 0.15f, center = Offset(r * 1.28f, bodyCy + r * 0.72f))
    drawCircle(Body, radius = r * 0.10f, center = Offset(r * 1.43f, bodyCy + r * 0.90f))

    // 耳朵
    rotate(-26f, pivot = Offset(-r * 0.58f, -r * 1.52f)) {
        drawOval(Body, topLeft = Offset(-r * 0.86f, -r * 1.90f), size = Size(r * 0.44f, r * 0.60f))
        drawOval(Inner.copy(alpha = 0.7f), topLeft = Offset(-r * 0.77f, -r * 1.76f), size = Size(r * 0.26f, r * 0.34f))
    }
    rotate(26f, pivot = Offset(r * 0.58f, -r * 1.52f)) {
        drawOval(Body, topLeft = Offset(r * 0.42f, -r * 1.90f), size = Size(r * 0.44f, r * 0.60f))
        drawOval(Inner.copy(alpha = 0.7f), topLeft = Offset(r * 0.51f, -r * 1.76f), size = Size(r * 0.26f, r * 0.34f))
    }

    // 毛边：一圈大小不一的小球，主体再盖上去
    val tufts = 15
    for (i in 0 until tufts) {
        val angle = (2.0 * PI * i / tufts).toFloat()
        val jitter = 0.96f + 0.05f * ((i * 7) % 3)
        drawCircle(
            color = Body,
            radius = r * (0.18f + 0.02f * (i % 3)),
            center = Offset(cos(angle) * r * jitter, bodyCy + sin(angle) * r * jitter),
        )
    }
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(BodyLight, Body),
            center = Offset(-r * 0.34f, bodyCy - r * 0.40f),
            radius = r * 1.7f,
        ),
        radius = r,
        center = Offset(0f, bodyCy),
    )

    // 小爪子：跳起来的时候举高高
    val armY = if (jumping) -r * 1.30f else -r * 0.72f
    val armTilt = if (jumping) -46f else 16f
    listOf(-1f, 1f).forEach { side ->
        rotate(armTilt * side, pivot = Offset(side * r * 0.92f, armY)) {
            drawOval(
                color = Body,
                topLeft = Offset(if (side < 0) -r * 1.18f else r * 0.74f, armY - r * 0.12f),
                size = Size(r * 0.44f, r * 0.26f),
            )
        }
    }

    // 脸
    val eyeY = bodyCy - r * 0.02f
    val eyeDx = r * 0.42f
    val eyeW = r * 0.60f
    val eyeH = r * 0.70f

    when (face) {
        HeixiuFace.HAPPY -> {
            // 开心：眼睛弯成月牙
            listOf(-1f, 1f).forEach { side ->
                val ecx = side * eyeDx
                drawArc(
                    color = EyeWhite,
                    startAngle = 205f,
                    sweepAngle = 130f,
                    useCenter = false,
                    topLeft = Offset(ecx - eyeW * 0.50f, eyeY - eyeH * 0.22f),
                    size = Size(eyeW, eyeH * 0.62f),
                    style = Stroke(width = r * 0.11f, cap = StrokeCap.Round),
                )
            }
            drawArc(
                color = Mouth,
                startAngle = 20f,
                sweepAngle = 140f,
                useCenter = true,
                topLeft = Offset(-r * 0.16f, bodyCy + r * 0.30f),
                size = Size(r * 0.32f, r * 0.26f),
            )
            // 腮红
            listOf(-1f, 1f).forEach { side ->
                drawOval(
                    color = Blush.copy(alpha = 0.35f),
                    topLeft = Offset(side * eyeDx + (if (side < 0) -r * 0.44f else r * 0.08f), eyeY + r * 0.20f),
                    size = Size(r * 0.36f, r * 0.20f),
                )
            }
        }

        HeixiuFace.SURPRISED -> {
            val bigW = eyeW * 1.10f
            val bigH = eyeH * 1.12f
            listOf(-1f, 1f).forEach { side ->
                val ecx = side * eyeDx
                drawOval(
                    color = EyeWhite,
                    topLeft = Offset(ecx - bigW * 0.5f, eyeY - bigH * 0.5f),
                    size = Size(bigW, bigH),
                )
                drawCircle(Pupil, radius = r * 0.13f, center = Offset(ecx, eyeY))
                drawCircle(Color.White.copy(alpha = 0.9f), radius = r * 0.05f, center = Offset(ecx - r * 0.05f, eyeY - r * 0.05f))
            }
            // 小嘴张成 O
            drawOval(
                color = Mouth,
                topLeft = Offset(-r * 0.11f, bodyCy + r * 0.30f),
                size = Size(r * 0.22f, r * 0.26f),
            )
        }

        HeixiuFace.CALM -> {
            listOf(-1f, 1f).forEach { side ->
                val ecx = side * eyeDx
                if (blink < 0.55f) {
                    val h = eyeH * (1f - blink)
                    drawOval(
                        color = EyeWhite,
                        topLeft = Offset(ecx - eyeW * 0.5f, eyeY - h * 0.5f),
                        size = Size(eyeW, h),
                    )
                    val pr = r * 0.20f * (1f - blink * 0.45f)
                    val px = ecx + look * r * 0.15f
                    drawCircle(Pupil, radius = pr, center = Offset(px, eyeY + r * 0.02f))
                    drawCircle(
                        color = Color.White.copy(alpha = 0.9f),
                        radius = r * 0.07f,
                        center = Offset(px - pr * 0.36f, eyeY - pr * 0.40f),
                    )
                } else {
                    // 闭眼
                    drawArc(
                        color = EyeWhite,
                        startAngle = 200f,
                        sweepAngle = 140f,
                        useCenter = false,
                        topLeft = Offset(ecx - eyeW * 0.5f, eyeY - eyeH * 0.26f),
                        size = Size(eyeW, eyeH * 0.56f),
                        style = Stroke(width = r * 0.10f, cap = StrokeCap.Round),
                    )
                }
            }
            // 嘴：小小的 ω
            listOf(-1f, 1f).forEach { side ->
                drawArc(
                    color = Mouth,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(side * r * 0.10f - (if (side < 0) r * 0.14f else 0f), bodyCy + r * 0.30f),
                    size = Size(r * 0.14f, r * 0.12f),
                    style = Stroke(width = r * 0.05f, cap = StrokeCap.Round),
                )
            }
        }
    }
}
