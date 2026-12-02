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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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

/** 猫身子和头的奶白色：比纯白软一点，深色主题上也亮得出来。 */
private val CatBody = Color(0xFFFDFBF7)

/** 五官、描边用的深色。 */
private val CatOutline = Color(0xFF3A2A2E)

/** 身体、耳朵、头的浅描边：白猫贴在浅色键盘上也不糊成一团。 */
private val CatOutlineSoft = Color(0xFF3A2A2E).copy(alpha = .22f)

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
                // 猫蹲在角上不动，按键时从它身上伸一条前腿到那个键上（手臂画在身体之前，根部被身体挡住）。
                val radius = catRadius(size) * scale
                val head = catAnchor(size, radius, config.corner)
                val towardKeyboard = if (config.corner == CatPawCorner.LEFT_TOP) 1f else -1f
                val shoulder = Offset(head.x + towardKeyboard * radius * .48f, head.y + radius * 1.15f)
                var pressing = false
                var pressingReach = 0f
                paws.forEach { paw ->
                    val rect = spotRect(paw.token) ?: return@forEach
                    val start = if (paw.start < 0L) frame else paw.start
                    val raw = ((frame - start).toFloat() / dropNanos).coerceIn(0f, 1f)
                    val eased = 1f - (1f - raw) * (1f - raw) * (1f - raw)
                    val retract = if (!paw.released || paw.releaseAt < 0L) 0f
                    else ((frame - paw.releaseAt).toFloat() / retractNanos).coerceIn(0f, 1f)
                    val reach = (eased * (1f - retract)).coerceIn(0f, 1f)
                    val alpha = opacity * (.45f + .55f * eased) * (1f - retract)
                    if (alpha <= 0f || reach <= 0f) return@forEach
                    if (retract < 1f) {
                        pressing = true
                        pressingReach = max(pressingReach, reach)
                    }
                    val target = rect.center
                    val hand = Offset(
                        shoulder.x + (target.x - shoulder.x) * reach,
                        shoulder.y + (target.y - shoulder.y) * reach,
                    )
                    drawCatArm(shoulder, hand, radius, CatBody, CatOutlineSoft, padColor, alpha,
                        min(rect.width, rect.height) * .27f * scale)
                }
                drawCatBody(head, radius, towardKeyboard, padColor, opacity, pressing, pressingReach)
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
 * 键上那种小爪子（「肉垫」和「爪印」两种样式）：[center] 是爪垫中心，[unit] 是参考半径。
 * 「挂角小猫」不走这里，见 [drawCatArm]、[drawCatBody]。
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

/** 猫蹲在角上时，头中心到角上留多少：先算头半径（键盘短边的 10%），再按百分比缩放。 */
private fun catRadius(size: Size): Float = min(size.width, size.height) * .10f

/** 猫头中心：贴着自己那个角，留出耳朵的位置（耳朵顶正好压在键盘边上）。 */
private fun catAnchor(size: Size, radius: Float, corner: CatPawCorner): Offset {
    val pad = radius * .18f
    val x = if (corner == CatPawCorner.LEFT_TOP) pad + radius * 1.02f
    else size.width - pad - radius * 1.02f
    return Offset(x, pad + radius * 1.5f)
}

/**
 * 一条前腿：从肩膀 [shoulder] 伸到 [hand]。中间往下鼓一点，看着像真的在够那个键；
 * 先画一圈浅浅的描边再画奶白色的腿，浅色键盘上也看得见。
 */
private fun DrawScope.drawCatArm(
    shoulder: Offset,
    hand: Offset,
    radius: Float,
    body: Color,
    outline: Color,
    padColor: Color,
    alpha: Float,
    pawUnit: Float,
) {
    val width = radius * .44f
    val mid = Offset((shoulder.x + hand.x) / 2f, (shoulder.y + hand.y) / 2f)
    // 手比肩底的时候鼓得少一点，免得太长一条弧。
    val sag = if (hand.y > shoulder.y) width * .55f else width * 1.6f
    val control = Offset(mid.x, mid.y + sag)
    val arm = Path().apply {
        moveTo(shoulder.x, shoulder.y)
        quadraticBezierTo(control.x, control.y, hand.x, hand.y)
    }
    drawPath(arm, outline.copy(alpha = alpha * .55f), style = Stroke(width * 1.3f, cap = StrokeCap.Round))
    drawPath(arm, body.copy(alpha = alpha), style = Stroke(width, cap = StrokeCap.Round))
    drawPad(hand, pawUnit, padColor, outline, alpha)
}

/**
 * 蹲在角上的那只猫：尾巴、身体、两只前爪、耳朵、头、五官。
 * [towardKeyboard] 是朝键盘中间的方向（右上角的猫是 -1），尾巴往反方向翘；
 * [pressing] 时整只猫往下压一点点，像真的在用力按。
 */
private fun DrawScope.drawCatBody(
    headCentre: Offset,
    radius: Float,
    towardKeyboard: Float,
    padColor: Color,
    alpha: Float,
    pressing: Boolean,
    pressStrength: Float,
) {
    val sink = if (pressing) radius * .06f * pressStrength.coerceIn(0f, 1f) else 0f
    val head = Offset(headCentre.x, headCentre.y + sink)
    val bodyWidth = radius * 1.38f
    val bodyHeight = radius * 1.5f
    val bodyTop = head.y + radius * .52f
    val bodyLeft = head.x - bodyWidth / 2f
    // 尾巴：从身体背后绕出来，末端翘一下。
    val tail = Path().apply {
        moveTo(head.x - towardKeyboard * bodyWidth * .30f, bodyTop + bodyHeight * .58f)
        quadraticBezierTo(
            head.x - towardKeyboard * bodyWidth * 1.02f, bodyTop + bodyHeight * .78f,
            head.x - towardKeyboard * bodyWidth * .92f, bodyTop + bodyHeight * .18f,
        )
    }
    drawPath(tail, CatOutlineSoft.copy(alpha = alpha * .5f), style = Stroke(radius * .46f, cap = StrokeCap.Round))
    drawPath(tail, CatBody.copy(alpha = alpha), style = Stroke(radius * .34f, cap = StrokeCap.Round))
    // 身体（坐着的一团）。
    drawRoundRect(
        CatBody.copy(alpha = alpha),
        topLeft = Offset(bodyLeft, bodyTop),
        size = Size(bodyWidth, bodyHeight),
        cornerRadius = CornerRadius(bodyWidth / 2.1f, bodyHeight / 2.3f),
    )
    // 两只前爪踩在身前。
    val frontPawW = bodyWidth * .30f
    val frontPawH = bodyHeight * .26f
    listOf(-.36f, .06f).forEach { dx ->
        drawOval(padColor.copy(alpha = alpha),
            Offset(head.x + bodyWidth * dx, bodyTop + bodyHeight * .60f), Size(frontPawW, frontPawH))
    }
    // 耳朵先画，脸盖在上面。
    val earPath = Path()
    listOf(-1f, 1f).forEach { side ->
        earPath.apply {
            moveTo(head.x + side * radius * .18f, head.y - radius * .78f)
            lineTo(head.x + side * radius * .72f, head.y - radius * 1.44f)
            lineTo(head.x + side * radius * .88f, head.y - radius * .40f)
            close()
        }
        drawPath(earPath, CatBody.copy(alpha = alpha))
        drawPath(earPath, CatOutlineSoft.copy(alpha = alpha * .55f),
            style = Stroke(max(1f, radius * .07f), join = StrokeJoin.Round))
        earPath.reset()
    }
    drawCircle(CatBody.copy(alpha = alpha), radius, head)
    drawCircle(CatOutlineSoft.copy(alpha = alpha * .5f), radius, head,
        style = Stroke(max(1f, radius * .06f)))
    // 眼睛（带一点高光，深色主题下也看得清）。
    val eyeY = head.y - radius * .06f
    val eyeR = radius * .17f
    listOf(-.36f, .36f).forEach { dx ->
        drawCircle(CatOutline.copy(alpha = alpha), eyeR, Offset(head.x + radius * dx, eyeY))
        drawCircle(Color.White.copy(alpha = alpha * .9f), eyeR * .34f,
            Offset(head.x + radius * dx - eyeR * .30f, eyeY - eyeR * .34f))
    }
    // 鼻子
    val nose = Path().apply {
        moveTo(head.x - radius * .11f, head.y + radius * .14f)
        lineTo(head.x + radius * .11f, head.y + radius * .14f)
        lineTo(head.x, head.y + radius * .29f)
        close()
    }
    drawPath(nose, padColor.copy(alpha = alpha))
    // 胡须：浅色猫身上用深一点的灰，不然看不见。
    val whisker = CatOutline.copy(alpha = alpha * .42f)
    val whiskerWidth = max(1f, radius * .05f)
    listOf(1f, -1f).forEach { side ->
        drawLine(whisker, Offset(head.x + side * radius * .34f, head.y + radius * .30f),
            Offset(head.x + side * radius * 1.18f, head.y + radius * .12f), whiskerWidth, StrokeCap.Round)
        drawLine(whisker, Offset(head.x + side * radius * .34f, head.y + radius * .48f),
            Offset(head.x + side * radius * 1.14f, head.y + radius * .58f), whiskerWidth, StrokeCap.Round)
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
