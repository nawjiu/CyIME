package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.graphics.BitmapFactory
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.roundToInt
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
    /** 每次原地蹦一下 +1（按删除键本身时）。 */
    var stompSeq by mutableStateOf(0)
        private set
    private var lastStompAt = 0L
    /** 站在删除键上：这时删除键的箭头淡出，让位给嘿咻。 */
    var isHome by mutableStateOf(true)
        private set
    internal val trail = mutableStateListOf<Rect>()

    fun onKeyPressed(rect: Rect) {
        if (rect.width <= 0f || rect.height <= 0f) return
        // 按的是删除键本身：站在上面就原地蹦一下，不在家就跳回来；连删时按节流，别一直抖。
        if (deleteRect.width > 0f && (rect.center - deleteRect.center).getDistance() < 2f) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastStompAt > 240) {
                lastStompAt = now
                if (isHome) stompSeq++ else requestHome()
            }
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

// 成品图（用户自己画的，不带尾巴）：待机 / 眨眼 / 开心 / 惊讶，280×235 透明 PNG，
// 放在 assets/heixiu/ 下，这里只负责挑哪张、画多大、画在哪。
private const val ART_W = 280f
private const val ART_H = 235f

private class HeixiuArt(context: Context) {
    val idle: ImageBitmap = load(context, "heixiu/idle.png")
    val blink: ImageBitmap = load(context, "heixiu/blink.png")
    val happy: ImageBitmap = load(context, "heixiu/happy.png")
    val surprised: ImageBitmap = load(context, "heixiu/surprised.png")

    private fun load(context: Context, path: String): ImageBitmap =
        BitmapFactory.decodeStream(context.applicationContext.assets.open(path)).asImageBitmap()
}

/**
 * 嘿咻。整层铺在键盘上，位置与大小都由删除键的矩形推出来，键多大它就多大。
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
    var jumping by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val art = remember(context) { HeixiuArt(context) }
    val home = stage.deleteRect

    // 宽按删除键取（键矮的时候再按高度兜底），高度按图 280×235 的比例折算。
    val artW = if (home.width > 0f) maxOf(home.width, home.height * 0.92f) else 0f
    val artH = artW * ART_H / ART_W
    // 跳跃速度（设置里的滑块，0.6~2 倍）：所有起跳、回位的时长都按它缩放。
    val speed = LocalKeyboardInputPreferences.current.heixiuJumpSpeed.coerceIn(0.6f, 2f)
    fun duration(base: Int) = (base / speed).toInt().coerceAtLeast(60)

    /** 键里的落脚点：整张图在键里垂直居中。 */
    fun anchorOf(rect: Rect): Offset = Offset(
        rect.center.x - origin.x,
        rect.center.y - origin.y + artH * 0.02f,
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
        hop(target, artH * 0.55f, duration((150 + distance / 6f).toInt().coerceIn(150, 320)))
    }

    // 按删除键本身：原地蹦一下（脚不离窝）。
    LaunchedEffect(stage.stompSeq) {
        if (stage.stompSeq == 0 || !ready) return@LaunchedEffect
        hop(currentPosition(), artH * 0.72f, duration(240))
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
        hop(anchorOf(stage.deleteRect), artH * 0.62f, duration((170 + distance / 5f).toInt().coerceIn(170, 320)))
        stage.arrivedHome()
        face = HeixiuFace.CALM
        stage.trail.clear()
    }

    // 蹲在删除键上时的小动作：眨眼、偶尔换个表情。
    LaunchedEffect(stage.isHome) {
        while (true) {
            delay(Random.nextLong(1400, 3400))
            if (!stage.isHome || jumping) continue
            animate(0f, 1f, animationSpec = tween(90)) { v, _ -> blink = v }
            animate(1f, 0f, animationSpec = tween(140)) { v, _ -> blink = v }
            if (!stage.isHome || jumping) continue
            val roll = Random.nextInt(100)
            if (roll < 8) {
                face = HeixiuFace.SURPRISED
                delay(650)
                face = HeixiuFace.CALM
            } else if (roll < 30) {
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
        if (!ready || artW <= 0f) return@Canvas
        val pos = currentPosition()
        // 地面影子：跳在空中时收小、变淡。
        val air = sin(PI.toFloat() * progress.coerceIn(0f, 1f))
        drawOval(
            color = Color.Black.copy(alpha = 0.20f - 0.10f * air),
            topLeft = Offset(pos.x - artW * 0.36f * (1f - 0.3f * air), pos.y - artH * 0.06f),
            size = Size(artW * 0.72f * (1f - 0.3f * air), artH * 0.13f),
        )
        val scaleY = squash
        val scaleX = 1f / sqrt(scaleY.coerceAtLeast(0.4f))
        val bmp = when {
            blink > 0.6f -> art.blink
            face == HeixiuFace.HAPPY -> art.happy
            face == HeixiuFace.SURPRISED -> art.surprised
            else -> art.idle
        }
        withTransform({
            translate(pos.x, pos.y)
            scale(scaleX, scaleY, Offset.Zero)
        }) {
            drawImage(
                image = bmp,
                dstOffset = IntOffset((-artW / 2f).roundToInt(), (-artH / 2f).roundToInt()),
                dstSize = IntSize(artW.roundToInt(), artH.roundToInt()),
            )
        }
    }
}
