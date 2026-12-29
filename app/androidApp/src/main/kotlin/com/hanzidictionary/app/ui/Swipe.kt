package com.hanzidictionary.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.ReadOnlyComposable
import androidx.annotation.DrawableRes
import com.hanzidictionary.app.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.hanzidictionary.core.commitDistance
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * Swipe gestures, hand-rolled on [detectHorizontalDragGestures].
 *
 * Material3's `SwipeToDismissBox` needs 1.3+ (this app resolves 1.2.1 through
 * compose-bom 2024.06.00) and models *dismissal* — a row that leaves the list. What the
 * study flows need is an *action* that fires and snaps back, plus a card that can be
 * thrown off-screen, so both live here.
 *
 * One gesture grammar across the whole app: **right = affirm** (save it, I knew it,
 * archive it), **left = negative** (didn't know it, take it off the list).
 */

/** What one end of a swipe does, and whether that affirms, denies or merely moves on. */
data class SwipeAction(val label: String, @DrawableRes val icon: Int, val tone: Tone) {
    enum class Tone { GOOD, BAD, PLAIN }

    val color: Color
        @Composable @ReadOnlyComposable get() = when (tone) {
            Tone.GOOD -> Ink.colors.ok
            Tone.BAD -> Ink.colors.meaning
            Tone.PLAIN -> Ink.colors.muted
        }
}

val AddAction = SwipeAction("Add to list", R.drawable.ic_plus, SwipeAction.Tone.GOOD)
val KnewAction = SwipeAction("Knew it", R.drawable.ic_check, SwipeAction.Tone.GOOD)
val ArchiveAction = SwipeAction("I know it", R.drawable.ic_archive, SwipeAction.Tone.GOOD)
val MissedAction = SwipeAction("Didn't know", R.drawable.ic_x, SwipeAction.Tone.BAD)
val RemoveAction = SwipeAction("Remove", R.drawable.ic_x, SwipeAction.Tone.BAD)
val SkipAction = SwipeAction("Skip", R.drawable.ic_arrow_up, SwipeAction.Tone.PLAIN)

// The commit-distance rule itself lives in :core (com.hanzidictionary.core.commitDistance)
// so it can be unit-tested; see its KDoc for why a flat threshold was unreachable.

/**
 * Clicks and long-presses for a swipeable child.
 *
 * Nested *under* the drag detector, not on its pointerInput. The drag claims a gesture
 * only after the finger moves past the touch slop, so a still long-press lands here, and
 * that movement cancels the press so the swipe can finish. The content must not be
 * clickable itself: a clickable child consumes the press and the long-press never fires.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PressableContent(
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    rippleOnTop: Boolean,
    content: @Composable () -> Unit,
) {
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val interaction = remember { MutableInteractionSource() }
    val ripple = LocalIndication.current
    if (onClick == null && onLongClick == null) {
        content()
        return
    }
    // invoke() on a nullable lambda is Unit?, which is not a () -> Unit body.
    val press = { click?.invoke(); Unit }
    val longPress: (() -> Unit)? = if (onLongClick == null) null else {
        { longClick?.invoke(); Unit }
    }
    Box(
        Modifier.fillMaxWidth().then(
            if (rippleOnTop) {
                Modifier.combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onLongClickLabel = if (longPress != null) "Select" else null,
                    onLongClick = longPress,
                    onClick = press,
                )
            } else {
                Modifier.combinedClickable(
                    onLongClickLabel = if (longPress != null) "Select" else null,
                    onLongClick = longPress,
                    onClick = press,
                )
            },
        ),
    ) {
        content()
        if (rippleOnTop) {
            // The tile is an opaque card, so a ripple painted behind the content never shows.
            Box(
                Modifier.matchParentSize()
                    .clip(PanelShape)
                    .indication(interaction, ripple),
            )
        }
    }
}

/**
 * A list row that fires [onSwipeRight]/[onSwipeLeft] once dragged past a threshold, then
 * springs back. Either action may be null, in which case that direction resists.
 *
 * Also exposes both as TalkBack custom actions — a swipe-only affordance is invisible to
 * a screen reader (spec §15 a11y). [onLongClick] joins them as "Select". Pass [onClick]
 * alongside it; see [PressableContent] for why the content then can't handle its own taps.
 */
@Composable
fun SwipeRow(
    rightAction: SwipeAction? = null,
    leftAction: SwipeAction? = null,
    onSwipeRight: (() -> Unit)? = null,
    onSwipeLeft: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val base = with(LocalDensity.current) { 88.dp.toPx() }
    val screenWidth = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }
    // Where this row sits in the window, so the drag below knows how much screen it has to
    // work with on each side of the point the finger went down.
    var originX by remember { mutableFloatStateOf(0f) }
    var rightThreshold by remember { mutableFloatStateOf(base) }
    var leftThreshold by remember { mutableFloatStateOf(base) }
    val right by rememberUpdatedState(onSwipeRight)
    val left by rememberUpdatedState(onSwipeLeft)
    val longClick by rememberUpdatedState(onLongClick)

    val actions = buildList {
        if (right != null && rightAction != null) {
            add(CustomAccessibilityAction(rightAction.label) { right?.invoke(); true })
        }
        if (left != null && leftAction != null) {
            add(CustomAccessibilityAction(leftAction.label) { left?.invoke(); true })
        }
        if (longClick != null) {
            add(CustomAccessibilityAction("Select") { longClick?.invoke(); true })
        }
    }

    Box(
        Modifier.fillMaxWidth()
            .semantics { customActions = actions }
            .onGloballyPositioned { originX = it.positionInWindow().x },
    ) {
        // The action behind the row, revealed proportionally to the drag so the gesture
        // explains itself the first time rather than needing a tutorial.
        val revealed = if (offset.value > 0) rightAction else leftAction
        if (revealed != null && offset.value != 0f) {
            val goal = if (offset.value > 0) rightThreshold else leftThreshold
            val progress = (abs(offset.value) / goal).coerceIn(0f, 1f)
            Row(
                Modifier.matchParentSize()
                    .clip(PanelShape)
                    .background(revealed.color.copy(alpha = 0.12f + 0.18f * progress))
                    .padding(horizontal = 16.dp),
                horizontalArrangement =
                    if (offset.value > 0) Arrangement.Start else Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineIcon(revealed.icon, null, 17.dp, revealed.color)
                Text(revealed.label, Modifier.padding(horizontal = 8.dp), style = Type.button, color = revealed.color)
            }
        }
        Box(
            Modifier
                .graphicsLayer { translationX = offset.value }
                .background(if (offset.value != 0f) Ink.colors.sheet else Color.Transparent)
                .then(
                    if (onSwipeRight != null || onSwipeLeft != null) {
                        // Keyed on Unit, never on the callbacks: callers pass fresh lambdas every
                        // recomposition, so keying on them would tear down the gesture detector
                        // mid-drag. rememberUpdatedState keeps the reads below current instead.
                        // Absent entirely when neither swipe is set, so a selection tap isn't
                        // competing with a drag that can never commit.
                        Modifier.pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { start ->
                                    val x = originX + start.x
                                    rightThreshold = commitDistance(base, screenWidth - x)
                                    leftThreshold = commitDistance(base, x)
                                },
                                onDragEnd = {
                                    val fired = when {
                                        offset.value >= rightThreshold -> right
                                        offset.value <= -leftThreshold -> left
                                        else -> null
                                    }
                                    fired?.invoke()
                                    scope.launch { offset.animateTo(0f, tween(180)) }
                                },
                                onDragCancel = { scope.launch { offset.animateTo(0f, tween(180)) } },
                            ) { change, dragAmount ->
                                val allowed = when {
                                    dragAmount > 0 && right == null -> 0f
                                    dragAmount < 0 && left == null -> 0f
                                    else -> dragAmount
                                }
                                if (allowed != 0f) {
                                    change.consume()
                                    scope.launch { offset.snapTo(offset.value + allowed) }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            PressableContent(onClick, onLongClick, rippleOnTop = false, content)
        }
    }
}

/**
 * The practice card: drag it, and past the threshold it flies off in that direction and
 * the next card takes its place. [key] identifies the card on screen — when it changes the
 * new card is reset to centre.
 *
 * Left/right are the graded verbs (knew it / didn't). An optional **up** swipe skips the
 * card — moves on without touching its memory — so the direction the horizontal grammar
 * leaves free carries the one action that isn't a grade. The dominant axis of the drag
 * decides, so a mostly-sideways throw never registers as a skip and vice-versa.
 *
 * Omitting [onSwipeUp] also narrows the card to **horizontal drags only**, which is what lets
 * it live inside a scrolling list: claiming vertical drags there would eat the scroll (and
 * every attempt to scroll past the card would register as a skip).
 */
@Composable
fun SwipeCard(
    key: Any?,
    rightAction: SwipeAction,
    leftAction: SwipeAction,
    onSwipeRight: () -> Unit,
    onSwipeLeft: () -> Unit,
    upAction: SwipeAction? = null,
    onSwipeUp: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val threshold = with(LocalDensity.current) { 120.dp.toPx() }
    val flyAway = with(LocalDensity.current) { 1200.dp.toPx() }
    val right by rememberUpdatedState(onSwipeRight)
    val left by rememberUpdatedState(onSwipeLeft)
    val up by rememberUpdatedState(onSwipeUp)

    LaunchedEffect(key) { offset.snapTo(Offset.Zero) }

    // Settling is shared; only which drags the card claims differs.
    val settle = {
        val v = offset.value
        when {
            up != null && -v.y >= threshold && -v.y > abs(v.x) ->
                scope.launch {
                    offset.animateTo(Offset(v.x, -flyAway), tween(160))
                    up?.invoke()
                }
            v.x >= threshold -> scope.launch {
                offset.animateTo(Offset(flyAway, v.y), tween(160))
                right()
            }
            v.x <= -threshold -> scope.launch {
                offset.animateTo(Offset(-flyAway, v.y), tween(160))
                left()
            }
            else -> scope.launch { offset.animateTo(Offset.Zero, tween(200)) }
        }
        Unit
    }
    // Scrolling content claims every vertical drag, even with nothing to scroll, so the card
    // takes the part of an upward drag the content has no use for.
    val skipPastScroll = remember {
        object : NestedScrollConnection {
            private var lifted = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (lifted == 0f || available.y <= 0f || source != NestedScrollSource.Drag) return Offset.Zero
                return lift(available.y.coerceAtMost(-lifted))
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (up == null || available.y >= 0f || source != NestedScrollSource.Drag) return Offset.Zero
                return lift(available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (lifted == 0f) return Velocity.Zero
                lifted = 0f
                settle()
                return available
            }

            private fun lift(dy: Float): Offset {
                lifted += dy
                val y = lifted
                scope.launch { offset.snapTo(Offset(0f, y)) }
                return Offset(0f, dy)
            }
        }
    }

    Box(
        modifier.fillMaxWidth().nestedScroll(skipPastScroll).semantics {
            customActions = buildList {
                add(CustomAccessibilityAction(rightAction.label) { right(); true })
                add(CustomAccessibilityAction(leftAction.label) { left(); true })
                if (up != null && upAction != null) {
                    add(CustomAccessibilityAction(upAction.label) { up?.invoke(); true })
                }
            }
        },
    ) {
        val o = offset.value
        // Skip only when up-drag dominates; otherwise the throw reads as left or right.
        val vertical = up != null && upAction != null && -o.y > abs(o.x)
        val hint = when {
            vertical -> upAction
            o.x > 0 -> rightAction
            else -> leftAction
        }
        val travel = if (vertical) -o.y else abs(o.x)
        val progress = (travel / threshold).coerceIn(0f, 1f)
        if (hint != null && (o.x != 0f || o.y != 0f)) {
            Box(
                Modifier.matchParentSize()
                    .clip(PanelShape)
                    .background(hint.color.copy(alpha = 0.10f * progress)),
                contentAlignment = when {
                    // Where the card has just been, not under where it is going.
                    vertical -> Alignment.BottomCenter
                    o.x > 0 -> Alignment.CenterStart
                    else -> Alignment.CenterEnd
                },
            ) {
                Box(Modifier.padding(20.dp)) { LineIcon(hint.icon, null, 44.dp, hint.color.copy(alpha = progress)) }
            }
        }
        Box(
            Modifier
                .graphicsLayer {
                    translationX = offset.value.x
                    translationY = offset.value.y
                    // A few degrees of tilt makes the throw feel physical rather than
                    // like a sliding panel.
                    rotationZ = (offset.value.x / 40f).coerceIn(-8f, 8f)
                }
                .pointerInput(key, onSwipeUp != null) {
                    val cancel = { scope.launch { offset.animateTo(Offset.Zero, tween(200)) }; Unit }
                    if (up != null) {
                        detectDragGestures(onDragEnd = settle, onDragCancel = cancel) { change, drag ->
                            change.consume()
                            scope.launch { offset.snapTo(offset.value + drag) }
                        }
                    } else {
                        // Horizontal only: vertical drags are left unconsumed so an enclosing
                        // list can scroll through the card.
                        detectHorizontalDragGestures(onDragEnd = settle, onDragCancel = cancel) { change, dx ->
                            change.consume()
                            scope.launch { offset.snapTo(offset.value.copy(x = offset.value.x + dx)) }
                        }
                    }
                },
        ) { content() }
    }
}

/** Fraction of the screen's width a grid tile must travel before its action will fire. See
 * [SwipeTile] for why it's this far. */
private const val TILE_COMMIT_FRACTION = 0.42f

/**
 * A grid tile that fires [onSwipeRight]/[onSwipeLeft] only once dragged nearly halfway
 * across the screen — or, when it starts too close to that edge for half a screen to exist,
 * once dragged to the edge (see [commitDistance]) — a deliberately expensive gesture.
 *
 * [SwipeRow]'s 88dp threshold is right for a full-width row you're reading one at a time,
 * but wrong for a dense grid: the tiles are small, they sit shoulder to shoulder, and one of
 * the two actions files something into a study list while the other takes it out of the
 * feed. A flick that costs 88dp is a flick you make by accident while scrolling.
 *
 * The three guards, which are the standard ones for a destructive-ish swipe:
 *   - **distance** — the tile has to cross most of the screen it can reach, which no scroll
 *     gesture does;
 *   - **haptics** — a tick the moment the action arms, so you feel the commit point *before*
 *     lifting your finger and can still back out by dragging back;
 *   - **visible state** — the tile tints toward the action's colour as it travels and only
 *     shows the action's icon once armed, so "will this fire?" is never a guess.
 *
 * Undo (the caller's snackbar) is the fourth. Vertical scrolling is untouched: this reads
 * horizontal drags only.
 *
 * [onLongClick] is a TalkBack "Select" action next to the swipes. Same press rules as
 * [SwipeRow]: pass [onClick] with it and keep the tile content itself non-clickable.
 */
@Composable
fun SwipeTile(
    key: Any?,
    rightAction: SwipeAction? = null,
    leftAction: SwipeAction? = null,
    onSwipeRight: (() -> Unit)? = null,
    onSwipeLeft: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val haptics = LocalHapticFeedback.current
    val screenWidth = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }
    val base = screenWidth * TILE_COMMIT_FRACTION
    // Where this tile sits in the window. A tile in the last column starts most of the way
    // across the screen, so how far its drag can go depends entirely on this.
    var originX by remember { mutableFloatStateOf(0f) }
    // Per-direction commit distances, fixed at the moment the finger goes down (that point,
    // not the tile's own edge, is what limits the drag).
    var rightThreshold by remember { mutableFloatStateOf(base) }
    var leftThreshold by remember { mutableFloatStateOf(base) }
    val right by rememberUpdatedState(onSwipeRight)
    val left by rememberUpdatedState(onSwipeLeft)
    val longClick by rememberUpdatedState(onLongClick)

    // A new tile in this slot starts centred — otherwise a dismissed find leaves the next
    // one already half-dragged.
    LaunchedEffect(key) { offset.snapTo(0f) }

    val travelled = abs(offset.value)
    val threshold = if (offset.value < 0) leftThreshold else rightThreshold
    val armed = travelled >= threshold
    // Fires on the false -> true edge only, which is exactly the moment worth announcing.
    LaunchedEffect(armed) {
        if (armed) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    val actions = buildList {
        if (right != null && rightAction != null) {
            add(CustomAccessibilityAction(rightAction.label) { right?.invoke(); true })
        }
        if (left != null && leftAction != null) {
            add(CustomAccessibilityAction(leftAction.label) { left?.invoke(); true })
        }
        if (longClick != null) {
            add(CustomAccessibilityAction("Select") { longClick?.invoke(); true })
        }
    }

    Box(
        modifier
            .semantics { customActions = actions }
            .onGloballyPositioned { originX = it.positionInWindow().x },
    ) {
        val hint = if (offset.value > 0) rightAction else leftAction
        Box(
            Modifier
                .graphicsLayer {
                    translationX = offset.value
                    // Lifting the tile as it travels separates it from the grid it's
                    // leaving, so a long drag looks intentional rather than like a glitch.
                    val lift = 1f + 0.08f * (travelled / threshold).coerceIn(0f, 1f)
                    scaleX = lift
                    scaleY = lift
                    rotationZ = (offset.value / 60f).coerceIn(-10f, 10f)
                }
                .then(
                    if (onSwipeRight != null || onSwipeLeft != null) {
                        Modifier.pointerInput(key) {
                            detectHorizontalDragGestures(
                                onDragStart = { start ->
                                    val x = originX + start.x
                                    rightThreshold = commitDistance(base, screenWidth - x)
                                    leftThreshold = commitDistance(base, x)
                                },
                                onDragEnd = {
                                    val fired = when {
                                        offset.value >= rightThreshold -> right
                                        offset.value <= -leftThreshold -> left
                                        else -> null
                                    }
                                    fired?.invoke()
                                    scope.launch { offset.animateTo(0f, tween(220)) }
                                },
                                onDragCancel = { scope.launch { offset.animateTo(0f, tween(220)) } },
                            ) { change, dragAmount ->
                                val allowed = when {
                                    dragAmount > 0 && right == null -> 0f
                                    dragAmount < 0 && left == null -> 0f
                                    else -> dragAmount
                                }
                                if (allowed != 0f) {
                                    change.consume()
                                    scope.launch { offset.snapTo(offset.value + allowed) }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            PressableContent(onClick, onLongClick, rippleOnTop = true, content)
            if (hint != null && travelled > 0f) {
                val progress = (travelled / threshold).coerceIn(0f, 1f)
                Box(
                    Modifier.matchParentSize()
                        .clip(PanelShape)
                        .background(hint.color.copy(alpha = 0.12f + 0.55f * progress)),
                    contentAlignment = Alignment.Center,
                ) {
                    // The icon appearing *is* the "you've gone far enough" signal, so it
                    // shows only once armed rather than fading in the whole way.
                    if (armed) LineIcon(hint.icon, null, 26.dp)
                }
            }
        }
    }
}
