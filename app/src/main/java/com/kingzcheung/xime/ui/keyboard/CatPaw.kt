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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import com.kingzcheung.xime.settings.CatPawConfig
import com.kingzcheung.xime.settings.CatPawCorner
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

/** 伸爪出去（挂角小猫）／爪子落到键上（肉垫、爪印）用多久（毫秒，除以速度倍数）。 */
private const val CAT_PAW_DROP_MS = 160f

/** 松手后缩回去多久。 */
private const val CAT_PAW_RETRACT_MS = 170f

/** 爪印淡掉用多久。 */
private const val CAT_PAW_MARK_MS = 780f

/** 键上那种爪子落地前从多高的地方掉下来（几个 unit）。 */
private const val CAT_PAW_DROP_HEIGHT = 3.2f

/** 肉垫的粉色。主题强调色偏暗时有它才像猫爪。 */
private val CatPawPink = Color(0xFFFF9DB4)

/** 小黑猫的毛色（罗小黑那种）：几乎纯黑，带一点点冷色。 */
private val CatFur = Color(0xFF1C1C22)

/** 毛的亮边：深色键盘上也能看出轮廓。 */
private val CatFurEdge = Color(0xFF7A7A88).copy(alpha = .40f)

/** 眼睛的白，瞳孔和鼻子的近黑。 */
private val CatEyeWhite = Color(0xFFFFFFFF)
private val CatEyeDark = Color(0xFF0E0E12)

@Stable
internal class CatPawField {
    /** 每次组合后由 [CatPawLayer] 写入。 */
    var config = CatPawConfig()

    /** 画布节点：键的坐标都换算到这一层里算。 */
    var layer: LayoutCoordinates? = null

    /** 还有爪子或爪印在走：有它才向系统要帧，停下来以后不占主线程。 */
    var running by mutableStateOf(false)
        private set

    /** 眨眼：0 睁着，1 闭上。只有猫蹲在角上、没按键的时候才眨（见 [CatPawLayer]）。 */
    var blink by mutableFloatStateOf(0f)

    /** 现在有手指按着、爪子还没收回去。 */
    internal val busy: Boolean get() = paws.any { !it.released }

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
        val config = this.config
        // 挂角小猫一直蹲在那儿，没按键也要画；另外两种样式的爪子只在按键时出现。
        if (paws.isEmpty() && marks.isEmpty() && config.style != CatPawStyle.CAT) return
        val frame = if (now < 0L) 0L else now
        val speed = config.speed.coerceIn(1f / 4f, 4f)
        val dropNanos = (CAT_PAW_DROP_MS / speed * 1_000_000f).toLong()
        val retractNanos = (CAT_PAW_RETRACT_MS / speed * 1_000_000f).toLong()
        val markNanos = (CAT_PAW_MARK_MS / speed * 1_000_000f).toLong()
        val padColor = if (config.pinkPads) CatPawPink else accent
        val opacity = config.opacity.coerceIn(0f, 1f)
        val scale = config.sizePercent.coerceIn(50, 160) / 100f
        with(canvas) {
            marks.forEach { mark ->
                val progress = if (mark.start < 0L) 0f
                else ((frame - mark.start).toFloat() / markNanos).coerceIn(0f, 1f)
                val fade = (1f - progress) * .45f * opacity
                if (fade > 0f) drawPrint(mark.rect.center, unitOf(mark.rect) * scale, padColor, fade)
            }
            if (config.style == CatPawStyle.CAT) {
                // 黑猫趴在键盘上沿：只露头和两只前爪。按哪个键，离得近的那只前爪伸过去按，另一只继续扒着边。
                val radius = catRadius(size) * scale
                val home = catAnchor(size, radius, config.corner)
                val towardKeyboard = if (config.corner == CatPawCorner.LEFT_TOP) 1f else -1f
                // 先把这一帧几条伸出去的腿算完：头的朝向要按「按得最实的那个键」定。
                var pressing = 0f
                var goalX = home.x
                var bestReach = -1f
                val reaches = ArrayList<Reach>(paws.size)
                paws.forEach { paw ->
                    val rect = spotRect(paw.token) ?: return@forEach
                    val start = if (paw.start < 0L) frame else paw.start
                    val raw = ((frame - start).toFloat() / dropNanos).coerceIn(0f, 1f)
                    val eased = 1f - (1f - raw) * (1f - raw) * (1f - raw)
                    val retract = if (!paw.released || paw.releaseAt < 0L) 0f
                    else ((frame - paw.releaseAt).toFloat() / retractNanos).coerceIn(0f, 1f)
                    val reach = (eased * (1f - retract)).coerceIn(0f, 1f)
                    val alpha = opacity * (.45f + .55f * eased) * (1f - retract)
                    if (alpha > 0f && reach > 0f) {
                        reaches += Reach(rect.center, reach, alpha)
                        if (reach > bestReach) {
                            bestReach = reach
                            goalX = rect.center.x
                        }
                        if (retract < 1f) pressing = max(pressing, reach)
                    }
                }
                // 头朝按的那个键偏过去、低一点（「低头看自己的爪子」）。
                val tilt = ((goalX - home.x) / (radius * 6f)).coerceIn(-1f, 1f)
                val head = Offset(home.x + tilt * radius * .34f, home.y + radius * .12f * pressing)
                val shoulder = Offset(head.x + towardKeyboard * radius * .46f, head.y + radius * 1.30f)
                reaches.forEach { reach ->
                    val hand = Offset(
                        shoulder.x + (reach.target.x - shoulder.x) * reach.progress,
                        shoulder.y + (reach.target.y - shoulder.y) * reach.progress,
                    )
                    drawHangingArm(shoulder, hand, radius, padColor, reach.alpha)
                }
                drawHangingCat(head, radius, towardKeyboard, padColor, opacity, blink, tilt, pressing)
            } else {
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
                        drawPawGlyph(center, unit, config.style, accent, padColor, alpha)
                    }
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
    val catStyle = LocalKeyboardInputPreferences.current.catPaw.style
    LaunchedEffect(field) {
        snapshotFlow { field.running }.collect { running ->
            if (running) while (field.running) withFrameNanos { field.advance(it) }
        }
    }
    // 待机时偶尔眨一下眼：只在「挂角小猫」下、并且没有手指按着的时候眨；
    // 不按键的日子只在眨眼那几十毫秒里重画这一层，平时一帧都不出。
    LaunchedEffect(field, catStyle) {
        if (catStyle != CatPawStyle.CAT) {
            field.blink = 0f
            return@LaunchedEffect
        }
        while (true) {
            kotlinx.coroutines.delay(kotlin.random.Random.nextLong(2800, 6400))
            if (field.busy) continue
            field.blink = 1f
            kotlinx.coroutines.delay(95)
            field.blink = 0f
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
 * 键上那种小爪子（「肉垫」和「爪印」两种样式）：[center] 是爪垫中心，[unit] 是参考半径。
 * 「挂角小猫」不走这里，见 [drawHangingArm]、[drawHangingCat]。
 */
private fun DrawScope.drawPawGlyph(
    center: Offset,
    unit: Float,
    style: CatPawStyle,
    color: Color,
    padColor: Color,
    alpha: Float,
) {
    if (unit <= 0f || alpha <= 0f) return
    when (style) {
        CatPawStyle.PAW -> drawPad(center, unit, padColor, color, alpha)
        CatPawStyle.PRINT -> drawPrint(center, unit, padColor, alpha)
        CatPawStyle.CAT -> Unit
    }
}

/** 猫趴在键盘上沿时，头半径：键盘短边的 10%，再乘设置里的百分比。 */
private fun catRadius(size: Size): Float = min(size.width, size.height) * .10f

/**
 * 猫头中心：趴在键盘上沿，耳朵尖刚好压在顶边以内（不然最上面那只耳朵会被键盘边界裁掉）。
 * 离自己那一侧留一个头半径多一点的边距。
 */
private fun catAnchor(size: Size, radius: Float, corner: CatPawCorner): Offset {
    val margin = radius * 1.15f
    val x = if (corner == CatPawCorner.LEFT_TOP) margin else size.width - margin
    return Offset(x, radius * 1.42f)
}

/** 这一帧一条伸出去的前腿：目标点、伸到几成、亮度。 */
private class Reach(val target: Offset, val progress: Float, val alpha: Float)

/**
 * 一条伸出去按键盘的前腿：从肩膀 [shoulder] 到 [hand]，黑色粗线，末端一只肉垫。
 * 先描一圈亮边，深色键盘上腿和背景也分得清。
 */
private fun DrawScope.drawHangingArm(
    shoulder: Offset,
    hand: Offset,
    radius: Float,
    padColor: Color,
    alpha: Float,
) {
    val width = radius * .44f
    val mid = Offset((shoulder.x + hand.x) / 2f, (shoulder.y + hand.y) / 2f)
    val sag = if (hand.y > shoulder.y) width * .45f else width * 1.5f
    val control = Offset(mid.x, mid.y + sag)
    val arm = Path().apply {
        moveTo(shoulder.x, shoulder.y)
        quadraticBezierTo(control.x, control.y, hand.x, hand.y)
    }
    drawPath(arm, CatFurEdge.copy(alpha = alpha * .45f), style = Stroke(width * 1.35f, cap = StrokeCap.Round))
    drawPath(arm, CatFur.copy(alpha = alpha), style = Stroke(width, cap = StrokeCap.Round))
    // 爪子按在键上：黑毛里露出的一点粉肉垫。
    drawPad(hand, radius * .32f, padColor, CatFur, alpha)
}

/**
 * 趴在键盘上沿的小黑猫：只画头和两只前爪，身子在键盘外面（不画）。
 * [towardKeyboard] 是朝键盘中间的方向（右上角的猫是 -1）；[tilt] 是头偏过去的方向（-1..1）；
 * [pressing] 是「正按着实」的强度，越大脖子压得越短；[blink] 1 = 闭眼。
 */
private fun DrawScope.drawHangingCat(
    headCentre: Offset,
    radius: Float,
    towardKeyboard: Float,
    padColor: Color,
    alpha: Float,
    blink: Float,
    tilt: Float,
    pressing: Float,
) {
    val closed = blink.coerceIn(0f, 1f)
    // 另一只爪子一直扒着键盘边（靠外侧那只）。
    val grip = Offset(headCentre.x - towardKeyboard * radius * .86f, headCentre.y + radius * .88f)
    // 脖子：头下面一小段黑毛，往下压时更短。
    val neckBottom = headCentre.y + radius * (1.24f - .18f * pressing.coerceIn(0f, 1f))
    val neck = Path().apply {
        moveTo(headCentre.x - radius * .70f, headCentre.y + radius * .28f)
        lineTo(headCentre.x + radius * .70f, headCentre.y + radius * .28f)
        lineTo(headCentre.x + radius * .46f, neckBottom)
        lineTo(headCentre.x - radius * .46f, neckBottom)
        close()
    }
    drawPath(neck, CatFur.copy(alpha = alpha))
    drawPad(grip, radius * .30f, padColor, CatFur, alpha * .95f)

    rotate(degrees = tilt * 13f, pivot = headCentre) {
        // 耳朵先画，脸盖上去。
        val ear = Path()
        listOf(-1f, 1f).forEach { side ->
            ear.apply {
                moveTo(headCentre.x + side * radius * .22f, headCentre.y - radius * .72f)
                lineTo(headCentre.x + side * radius * .80f, headCentre.y - radius * 1.40f)
                lineTo(headCentre.x + side * radius * .94f, headCentre.y - radius * .30f)
                close()
            }
            drawPath(ear, CatFur.copy(alpha = alpha))
            ear.reset()
        }
        drawCircle(CatFur.copy(alpha = alpha), radius, headCentre)
        drawCircle(CatFurEdge.copy(alpha = alpha * .55f), radius, headCentre,
            style = Stroke(max(1f, radius * .05f)))
        // 眼睛：睁着是两个白眼珠带黑瞳（罗小黑那种），闭眼压成一条。
        val eyeR = radius * .28f
        val eyeY = headCentre.y - radius * .02f
        val open = 1f - closed * .9f
        listOf(-.40f, .40f).forEach { dx ->
            val cx = headCentre.x + radius * dx
            drawOval(CatEyeWhite.copy(alpha = alpha),
                Offset(cx - eyeR * .80f, eyeY - eyeR * open), Size(eyeR * 1.60f, max(radius * .04f, eyeR * 2f * open)))
            if (open > .5f) {
                drawCircle(CatEyeDark.copy(alpha = alpha), eyeR * .42f, Offset(cx, eyeY + eyeR * .22f))
            }
        }
        // 鼻子、胡须。
        val nose = Path().apply {
            moveTo(headCentre.x - radius * .10f, headCentre.y + radius * .28f)
            lineTo(headCentre.x + radius * .10f, headCentre.y + radius * .28f)
            lineTo(headCentre.x, headCentre.y + radius * .42f)
            close()
        }
        drawPath(nose, padColor.copy(alpha = alpha))
        val whisker = Color.White.copy(alpha = alpha * .55f)
        val whiskerWidth = max(1f, radius * .045f)
        listOf(1f, -1f).forEach { side ->
            drawLine(whisker, Offset(headCentre.x + side * radius * .50f, headCentre.y + radius * .24f),
                Offset(headCentre.x + side * radius * 1.34f, headCentre.y + radius * .08f),
                whiskerWidth, StrokeCap.Round)
            drawLine(whisker, Offset(headCentre.x + side * radius * .50f, headCentre.y + radius * .42f),
                Offset(headCentre.x + side * radius * 1.28f, headCentre.y + radius * .50f),
                whiskerWidth, StrokeCap.Round)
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
