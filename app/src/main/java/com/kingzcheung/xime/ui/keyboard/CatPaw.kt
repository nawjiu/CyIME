package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import com.kingzcheung.xime.settings.CatPawConfig
import com.kingzcheung.xime.settings.CatPawStyle
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import kotlin.math.max
import kotlin.math.min

/**
 * 小猫按键（用户 12-02：「幸福输入法」那种，敲键盘的小猫）。
 *
 * 按下一个键，一只小猫从上方伸爪子按在这个键上；按着不放就一直压着，松手缩回去，
 * 键上留一个爪印慢慢淡掉。画法照 KeyGapLight 的规矩：
 * - 只多画一层，不改任何键的大小、位置，也不让键重组（帧钟只重画这一层）；
 * - 不拦触摸，只旁观按下和松手；
 * - 开关关着时 [LocalCatPaw] 是 null，键上不多挂任何东西。
 *
 * 位置不缓存：每次画的时候按每个键当前的坐标现算，所以悬浮键盘拖动、改键盘大小的时候
 * 爪子跟着键走，不会留在半空中。
 */

/** 当前键盘的猫爪画布；小猫按键关着、或这块键盘不画它时是 null。 */
internal val LocalCatPaw = staticCompositionLocalOf<CatPawField?> { null }

/** 同时按下的猫最多这么多只，打得再快也不会越积越多。 */
private const val MAX_PAWS = 6

/** 同时留着的爪印最多这么多。 */
private const val MAX_MARKS = 8

/** 爪子从上方落到键上多久（毫秒，除以速度倍数）。 */
private const val CAT_PAW_DROP_MS = 150f

/** 松手后缩回去多久。 */
private const val CAT_PAW_RETRACT_MS = 170f

/** 爪印淡掉用多久。 */
private const val CAT_PAW_MARK_MS = 780f

/** 爪子落地前从多高的地方掉下来（几个 unit）。 */
private const val CAT_PAW_DROP_HEIGHT = 3.2f

/** 肉垫的粉色。主题强调色偏暗时有它才像猫爪。 */
private val CatPawPink = Color(0xFFFF9DB4)

@Stable
internal class CatPawField {
    /** 每次组合后由 [CatPawLayer] 写入。 */
    var config = CatPawConfig()

    /** 画布节点：键的坐标都换算到这一层里算。 */
    var layer: LayoutCoordinates? = null

    /** 还有爪子或爪印在走：有它才向系统要帧，停下来以后不占主线程。 */
    var running by mutableStateOf(false)
        private set

    private class Paw(val token: Any) {
        /** 起落时间（帧钟）；-1 = 还没到第一帧。 */
        var start = -1L
        var released = false
        var releaseAt = -1L
    }

    private class Mark(val token: Any, val rect: Rect) {
        var start = -1L
    }

    private val paws = ArrayList<Paw>(MAX_PAWS)
    private val marks = ArrayList<Mark>(MAX_MARKS)
    private val spots = LinkedHashMap<Any, LayoutCoordinates>()
    private var now = -1L

    internal fun attach(coordinates: LayoutCoordinates) {
        layer = coordinates
    }

    /** 键帽登记位置（窗口坐标，画的时候再换算）。 */
    internal fun place(token: Any, coordinates: LayoutCoordinates) {
        spots[token] = coordinates
    }

    /** 键从键盘上拿掉了。 */
    internal fun forget(token: Any) {
        spots.remove(token)
        paws.removeAll { it.token === token }
    }

    internal fun press(token: Any) {
        if (paws.none { it.token === token && !it.released }) {
            if (paws.size >= MAX_PAWS) paws.removeAt(0)
            // 起点留空：落到第一帧的时候才算，按下当帧不会一下子跳到最后。
            paws += Paw(token)
        }
        running = true
    }

    /** 松手：爪子缩回去，设置里开着就顺手留一个爪印。 */
    internal fun release(token: Any) {
        val paw = paws.lastOrNull { it.token === token } ?: return
        paw.released = true
        addMark(token)
        running = true
    }

    /** 留一个爪印；同一个键上一次的印还没淡完就不再叠一个。 */
    private fun addMark(token: Any) {
        if (!config.mark || marks.any { it.token === token }) return
        val rect = spotRect(token) ?: return
        if (marks.size >= MAX_MARKS) marks.removeAt(0)
        marks += Mark(token, rect)
    }

    /** 一帧：[frameTimeNanos] 是这一帧的时间，走完的爪子和爪印在这里清掉。 */
    internal fun advance(frameTimeNanos: Long) {
        now = frameTimeNanos
        val speed = config.speed.coerceIn(1f / 4f, 4f)
        val dropNanos = (CAT_PAW_DROP_MS / speed * 1_000_000f).toLong()
        val retractNanos = (CAT_PAW_RETRACT_MS / speed * 1_000_000f).toLong()
        val markNanos = (CAT_PAW_MARK_MS / speed * 1_000_000f).toLong()
        // animating = 这一帧之后还有东西要动，才继续要下一帧；
        // 按住不动的爪子不算（停在键上不动就不出帧，和键缝动效一个规矩）。
        var animating = false
        val iterator = paws.iterator()
        while (iterator.hasNext()) {
            val paw = iterator.next()
            val start = startOf(paw, frameTimeNanos)
            val landed = frameTimeNanos - start >= dropNanos
            // 设置里「按住时压着」关着：落地就自己收回去，并且留一个爪印。
            if (!config.hold && !paw.released && landed) {
                paw.released = true
                addMark(paw.token)
            }
            if (paw.released) {
                if (paw.releaseAt < 0L) paw.releaseAt = frameTimeNanos
                if (frameTimeNanos - paw.releaseAt >= retractNanos) {
                    iterator.remove()
                    continue
                }
                animating = true
            } else if (!landed) {
                animating = true
            }
        }
        val markIterator = marks.iterator()
        while (markIterator.hasNext()) {
            val mark = markIterator.next()
            if (mark.start < 0L) mark.start = frameTimeNanos
            if (frameTimeNanos - mark.start >= markNanos) {
                markIterator.remove()
                continue
            }
            animating = true
        }
        running = animating
    }

    private fun startOf(paw: Paw, frameTimeNanos: Long): Long {
        if (paw.start < 0L) paw.start = frameTimeNanos
        return paw.start
    }

    private fun spotRect(token: Any): Rect? {
        val layer = layer?.takeIf { it.isAttached } ?: return null
        val spot = spots[token]?.takeIf { it.isAttached } ?: return null
        return runCatching { layer.localBoundingBoxOf(spot, clipBounds = false) }.getOrNull()
    }

    internal fun draw(canvas: DrawScope, accent: Color) {
        if (paws.isEmpty() && marks.isEmpty()) return
        val config = this.config
        val frame = if (now < 0L) 0L else now
        val speed = config.speed.coerceIn(1f / 4f, 4f)
        val dropNanos = (CAT_PAW_DROP_MS / speed * 1_000_000f).toLong()
        val retractNanos = (CAT_PAW_RETRACT_MS / speed * 1_000_000f).toLong()
        val markNanos = (CAT_PAW_MARK_MS / speed * 1_000_000f).toLong()
        val padColor = if (config.pinkPads) CatPawPink else accent
        val opacity = config.opacity.coerceIn(0f, 1f)
        val scale = config.sizePercent.coerceIn(60, 160) / 100f
        with(canvas) {
            marks.forEach { mark ->
                val progress = if (mark.start < 0L) 0f
                else ((frame - mark.start).toFloat() / markNanos).coerceIn(0f, 1f)
                val fade = (1f - progress) * .45f * opacity
                if (fade > 0f) {
                    val unit = unitOf(mark.rect) * scale
                    drawPawGlyph(mark.rect.center, unit, CatPawStyle.PRINT, padColor, padColor, fade, size.height)
                }
            }
            paws.forEach { paw ->
                val rect = spotRect(paw.token) ?: return@forEach
                val start = if (paw.start < 0L) frame else paw.start
                val drop = ((frame - start).toFloat() / dropNanos).coerceIn(0f, 1f)
                val retract = if (!paw.released || paw.releaseAt < 0L) 0f
                else ((frame - paw.releaseAt).toFloat() / retractNanos).coerceIn(0f, 1f)
                val eased = 1f - (1f - drop) * (1f - drop) * (1f - drop)
                val unit = unitOf(rect) * scale
                val lift = -(1f - eased) * unit * CAT_PAW_DROP_HEIGHT - retract * retract * unit * 2.6f
                // 落地当帧就看得见（第一帧 alpha 从 35% 起跳，一帧之后才完全显出来）。
                val alpha = opacity * (.35f + .65f * eased) * (1f - retract)
                if (alpha > 0f) {
                    val center = Offset(rect.center.x, rect.center.y + lift + if (drop >= 1f) unit * .05f else 0f)
                    drawPawGlyph(center, unit, config.style, accent, padColor, alpha, size.height)
                }
            }
        }
    }

    /** 一个键的爪子参考半径（像素）：跟键走，正方形的键里正好占满。 */
    private fun unitOf(rect: Rect): Float =
        min(rect.width, rect.height) * .40f
}

/** 一个键的猫爪画布；小猫按键关着时是 null。 */
@Composable
internal fun rememberCatPawField(): CatPawField? {
    val preferences = LocalKeyboardInputPreferences.current
    val enabled = preferences.catPaw.enabled
    val field = remember(enabled) { if (enabled) CatPawField() else null }
    if (field != null) SideEffect { field.config = preferences.catPaw }
    return field
}

/**
 * 猫爪层：一块和键盘一样大的画布，画在所有键上面。改动效只重画这一层，键盘本体不重组。
 * 和 KeyGapLightLayer 一样，有动效在走才向系统要帧。
 */
@Composable
internal fun CatPawLayer(field: CatPawField?, modifier: Modifier = Modifier) {
    if (field == null) return
    val accent = LocalKeyboardPalette.current?.accent ?: MaterialTheme.colorScheme.primary
    LaunchedEffect(field) {
        snapshotFlow { field.running }.collect { running ->
            if (running) while (field.running) withFrameNanos { field.advance(it) }
        }
    }
    Spacer(modifier
        .onGloballyPositioned { field.attach(it) }
        .drawBehind { field.draw(this, accent) })
}

/**
 * 挂在键帽上：登记键的位置，旁观按下和松手。不消费触摸，不影响拂动、长按和滑动选字。
 * 没有猫爪层时返回空 Modifier（开关关着不多挂任何东西）。
 */
@Composable
internal fun keyCatPawSource(): Modifier {
    val field = LocalCatPaw.current ?: return Modifier
    val token = remember(field) { Any() }
    DisposableEffect(field, token) { onDispose { field.forget(token) } }
    return Modifier
        .onGloballyPositioned { field.place(token, it) }
        .pointerInput(field, token) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                field.press(token)
                // 松手（或手势被系统收走）才收回去；只旁观，不吃事件。
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.none { it.pressed }) break
                }
                field.release(token)
            }
        }
}

/**
 * 画一只爪子（或一只小猫）。[center] 是爪垫中心，[unit] 是参考半径，
 * [layerHeight] 只用来把小猫的头压在键盘顶边以内（最上面一排不会只露半个脑袋）。
 */
private fun DrawScope.drawPawGlyph(
    center: Offset,
    unit: Float,
    style: CatPawStyle,
    color: Color,
    padColor: Color,
    alpha: Float,
    layerHeight: Float,
) {
    if (unit <= 0f || alpha <= 0f) return
    when (style) {
        CatPawStyle.PAW -> drawPad(center, unit, padColor, color, alpha)
        CatPawStyle.PRINT -> drawPrint(center, unit, padColor, alpha)
        CatPawStyle.CAT -> {
            val headRadius = unit * .95f
            val head = Offset(center.x, max(center.y - unit * 1.55f, headRadius + 2f).coerceAtMost(max(2f, layerHeight - headRadius)))
            // 两条前腿：从猫脸底下伸到爪垫。
            val legTop = head.y + headRadius * .5f
            val legHeight = max(0f, center.y - unit * .15f - legTop)
            if (legHeight > 0f) {
                drawRoundRect(color,
                    topLeft = Offset(center.x - unit * .30f, legTop),
                    size = Size(unit * .60f, legHeight),
                    cornerRadius = CornerRadius(unit * .30f), alpha = alpha)
            }
            // 耳朵先画，脸盖在上面。
            val earPath = Path()
            listOf(-1f, 1f).forEach { side ->
                earPath.apply {
                    moveTo(head.x + side * headRadius * .18f, head.y - headRadius * .80f)
                    lineTo(head.x + side * headRadius * .76f, head.y - headRadius * 1.38f)
                    lineTo(head.x + side * headRadius * .84f, head.y - headRadius * .42f)
                    close()
                }
                drawPath(earPath, color, alpha = alpha)
                earPath.reset()
            }
            drawCircle(color, headRadius, head, alpha = alpha)
            // 眼睛、鼻子、胡须：白色 + 肉垫粉，深色主题下也看得清。
            val dark = Color(0xFF3A2A2E)
            val eyeY = head.y - headRadius * .10f
            drawCircle(dark.copy(alpha = alpha), headRadius * .15f, Offset(head.x - headRadius * .34f, eyeY))
            drawCircle(dark.copy(alpha = alpha), headRadius * .15f, Offset(head.x + headRadius * .34f, eyeY))
            drawCircle(padColor, headRadius * .13f, Offset(head.x, head.y + headRadius * .26f), alpha = alpha)
            val whisker = Color.White.copy(alpha = alpha * .85f)
            val whiskerWidth = max(1f, headRadius * .055f)
            drawLine(whisker, Offset(head.x - headRadius * .42f, head.y + headRadius * .34f),
                Offset(head.x - headRadius * 1.15f, head.y + headRadius * .18f), whiskerWidth, StrokeCap.Round)
            drawLine(whisker, Offset(head.x - headRadius * .42f, head.y + headRadius * .52f),
                Offset(head.x - headRadius * 1.12f, head.y + headRadius * .62f), whiskerWidth, StrokeCap.Round)
            drawLine(whisker, Offset(head.x + headRadius * .42f, head.y + headRadius * .34f),
                Offset(head.x + headRadius * 1.15f, head.y + headRadius * .18f), whiskerWidth, StrokeCap.Round)
            drawLine(whisker, Offset(head.x + headRadius * .42f, head.y + headRadius * .52f),
                Offset(head.x + headRadius * 1.12f, head.y + headRadius * .62f), whiskerWidth, StrokeCap.Round)
            drawPad(center, unit * .62f, padColor, color, alpha)
        }
    }
}

/** 实心的肉垫：一个大掌垫加四个趾垫，底下垫一圈浅色描边，看起来像白色手套。 */
private fun DrawScope.drawPad(center: Offset, unit: Float, padColor: Color, outline: Color, alpha: Float) {
    if (unit <= 0f) return
    val rim = max(1f, unit * .10f)
    val palmTopLeft = Offset(center.x - unit * .60f, center.y - unit * .06f)
    val palmSize = Size(unit * 1.20f, unit * .96f)
    val toes = listOf(
        -0.62f to -0.62f,
        -0.22f to -0.92f,
        0.22f to -0.92f,
        0.62f to -0.62f,
    )
    // 先描边，再填色：描边大一圈，看起来更软。
    drawOval(outline.copy(alpha = alpha * .35f),
        Offset(palmTopLeft.x - rim, palmTopLeft.y - rim), Size(palmSize.width + rim * 2, palmSize.height + rim * 2))
    toes.forEach { (dx, dy) ->
        drawCircle(outline.copy(alpha = alpha * .35f), unit * .30f + rim,
            Offset(center.x + unit * dx, center.y + unit * dy))
    }
    drawOval(padColor, palmTopLeft, palmSize, alpha = alpha)
    toes.forEach { (dx, dy) ->
        drawCircle(padColor, unit * .30f, Offset(center.x + unit * dx, center.y + unit * dy), alpha = alpha)
    }
}

/** 线稿爪印：只有一个轮廓，按下去像在键上盖了个印。 */
private fun DrawScope.drawPrint(center: Offset, unit: Float, color: Color, alpha: Float) {
    if (unit <= 0f) return
    val stroke = Stroke(width = max(1f, unit * .13f), cap = StrokeCap.Round)
    drawOval(color, Offset(center.x - unit * .60f, center.y - unit * .06f),
        Size(unit * 1.20f, unit * .96f), alpha = alpha, style = stroke)
    listOf(
        -0.62f to -0.62f,
        -0.22f to -0.92f,
        0.22f to -0.92f,
        0.62f to -0.62f,
    ).forEach { (dx, dy) ->
        drawCircle(color, unit * .29f, Offset(center.x + unit * dx, center.y + unit * dy),
            alpha = alpha, style = stroke)
    }
}
