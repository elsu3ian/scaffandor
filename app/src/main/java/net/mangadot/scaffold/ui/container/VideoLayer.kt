package net.mangadot.scaffold.ui.container

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.mangadot.scaffold.R
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.engine.YouTubePages
import kotlin.math.abs

/**
 * The page a video plays on, laid over the page for browsing. It slides up when a video is picked,
 * and a swipe down on the video, or back, shrinks it to a small player above the bottom bar, where it
 * goes on playing. A tap or a swipe up brings it back, and a swipe down there closes it.
 *
 * On the way down the video stays as wide as the screen while its page fades, and only shrinks at the
 * end. The page itself keeps its full size throughout and is only drawn smaller, so nothing on it has
 * to be laid out again while it moves.
 */
@SuppressLint("ViewConstructor")
class VideoLayer(
    context: Context,
    val webView: DeckWebView,
    private val onToggle: () -> Unit,
    private val onClosed: () -> Unit,
    private val onChanged: () -> Unit
) : FrameLayout(context) {

    private enum class Place { CLOSED, FULL, SMALL }

    private var place = Place.CLOSED
    val isOpen: Boolean get() = place != Place.CLOSED
    val isFull: Boolean get() = place == Place.FULL

    private val density = resources.displayMetrics.density
    private val smallHeight = 60 * density
    // The site's own bottom bar, which the small player rests on, as a share of the height
    private var barShare = 0f
    // The site's top bar, which every video page leaves room for. It's kept out of view, above the video.
    private val siteBar: Int get() = if (isWide) 0 else (48 * density).toInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    // 0 when full, 1 when small, and on to 2 as it's swiped off the bottom
    private var shrink = 0f
    // How far below its place it is while it slides up
    private var slide = 0f
    private var watched = 0f
    private var animator: ValueAnimator? = null

    private val back = Paint().apply { color = Color.rgb(15, 15, 15) }
    private val line = Paint().apply { color = Color.rgb(255, 0, 51) }
    private val clip = Rect()
    // The video's picture, until the page has the video itself
    private val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
        pivotX = 0f
        pivotY = 0f
    }
    private var posterOf: String? = null
    private val hidePoster = Runnable { dropPoster() }
    private val title = label(14f, bold = true)
    private val channel = label(12f, bold = false)
    private val toggle = button(R.drawable.ic_pause, "Pause") { onToggle() }
    private val close = button(R.drawable.ic_close, "Close") { close() }
    private val names = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(title)
        addView(channel)
    }
    private val small = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        contentDescription = "Small player"
        setOnClickListener { expand() }
        addView(names, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val side = (48 * density).toInt()
        addView(toggle, LinearLayout.LayoutParams(side, side))
        addView(close, LinearLayout.LayoutParams(side, side))
    }

    init {
        setWillNotDraw(false)
        visibility = View.GONE
        // Over the page for browsing, under the dock ball
        elevation = 8 * density
        outlineProvider = null
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(poster, LayoutParams(0, 0))
        addView(small, LayoutParams(LayoutParams.MATCH_PARENT, smallHeight.toInt(), Gravity.TOP))
        webView.pivotX = 0f
        // Drawn as one with its page. Android may otherwise put the video on a surface of its own, which
        // lags behind when the page is moved, scrolled or covered.
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    private fun label(size: Float, bold: Boolean) = TextView(context).apply {
        textSize = size
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(Color.WHITE)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD) else alpha = 0.7f
    }

    private fun button(icon: Int, name: String, action: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        contentDescription = name
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val inset = (12 * density).toInt()
        setPadding(inset, inset, inset, inset)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        setOnClickListener { action() }
    }

    // --- What it shows

    /** The video with this [id] was picked, and its page may take a moment. */
    fun expect(id: String) {
        posterOf = id
        poster.setImageDrawable(null)
        poster.visibility = View.VISIBLE
        title.text = ""
        channel.text = ""
        watched = 0f
        removeCallbacks(hidePoster)
        postDelayed(hidePoster, POSTER_LIMIT_MS)
    }

    fun showPoster(id: String, picture: Bitmap) {
        if (posterOf == id) poster.setImageBitmap(picture)
    }

    private fun dropPoster() {
        removeCallbacks(hidePoster)
        posterOf = null
        poster.visibility = View.GONE
        poster.setImageDrawable(null)
    }

    fun show(state: YouTubePages.State) {
        // Still the video before it
        if (posterOf != null && state.id != posterOf) return
        if (posterOf != null) dropPoster()
        title.text = state.title
        channel.text = state.channel
        toggle.setImageResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play)
        toggle.contentDescription = if (state.playing) "Pause" else "Play"
        watched = state.progress
        if (shrink > 0f) invalidate()
    }

    fun setBottomBar(share: Float) {
        if (barShare == share) return
        barShare = share
        if (shrink > 0f && animator?.isRunning != true && !dragging) moveTo(shrink)
    }

    fun setBackgroundTone(color: Int) {
        back.color = color
        val light = Color.luminance(color) > 0.5f
        val ink = if (light) Color.rgb(15, 15, 15) else Color.WHITE
        title.setTextColor(ink)
        channel.setTextColor(ink)
        listOf(toggle, close).forEach { it.imageTintList = ColorStateList.valueOf(ink) }
        invalidate()
    }

    // --- Where it is

    fun open() {
        val from = if (place == Place.CLOSED) 1f else slide
        val shrunk = if (place == Place.CLOSED) 0f else shrink
        visibility = View.VISIBLE
        settle(Place.FULL)
        // Laid out first, or there'd be no height to slide over
        post { animateTo(fromShrink = shrunk, toShrink = 0f, fromSlide = from) }
    }

    fun expand() {
        if (place != Place.SMALL) return
        settle(Place.FULL)
        animateTo(toShrink = 0f)
    }

    fun minimize() {
        if (place != Place.FULL) return
        settle(Place.SMALL)
        animateTo(toShrink = 1f)
    }

    fun close() {
        if (place == Place.CLOSED) return
        settle(Place.CLOSED)
        onClosed()
        animateTo(toShrink = 2f) { if (place == Place.CLOSED) visibility = View.GONE }
    }

    private fun settle(next: Place) {
        if (place == next) return
        place = next
        onChanged()
    }

    private fun animateTo(fromShrink: Float = shrink, toShrink: Float, fromSlide: Float = slide, then: () -> Unit = {}) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                val done = it.animatedValue as Float
                slide = fromSlide * (1 - done)
                // Exactly there in the end, which the sum can miss by a hair
                moveTo(if (done == 1f) toShrink else fromShrink + (toShrink - fromShrink) * done)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) then() }
            })
            start()
        }
    }

    private val videoHeight: Float get() = if (isWide) height.toFloat() else width * 9f / 16
    private val isWide: Boolean get() = width > height
    private val smallTop: Float get() = height - smallHeight - (height * barShare).toInt()

    private fun between(from: Float, to: Float, at: Float) = from + (to - from) * at.coerceIn(0f, 1f)

    private fun topOf(at: Float) = between(0f, smallTop, at) + (at - 1).coerceAtLeast(0f) * (height - smallTop) + slide * height

    // The video fills the width until it's nearly there
    private fun scaleAt(at: Float) = between(1f, smallHeight / videoHeight, (at - SHRINKS_FROM) / (1 - SHRINKS_FROM))

    private fun bottomOf(at: Float) = topOf(at) + between(height.toFloat(), smallHeight, at)
        .coerceAtLeast(videoHeight * scaleAt(at))

    private fun moveTo(at: Float) {
        shrink = at
        if (width == 0) return
        val top = topOf(at)
        val scale = scaleAt(at)
        webView.scaleX = scale
        webView.scaleY = scale
        webView.translationY = top
        clip.set(0, siteBar, width, siteBar + ((bottomOf(at) - top) / scale).toInt())
        webView.clipBounds = clip
        poster.scaleX = scale
        poster.scaleY = scale
        poster.translationY = top
        small.translationY = top
        small.alpha = ((at - 0.85f) / 0.15f).coerceIn(0f, 1f)
        small.visibility = if (at > 0.85f) View.VISIBLE else View.GONE
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val wide = width > MeasureSpec.getSize(heightMeasureSpec)
        val video = if (wide) MeasureSpec.getSize(heightMeasureSpec) else width * 9 / 16
        val bar = if (wide) 0 else (48 * density).toInt()
        (webView.layoutParams as LayoutParams).topMargin = -bar
        webView.pivotY = bar.toFloat()
        poster.layoutParams.width = width
        poster.layoutParams.height = video
        // Beside the video, which is as wide as its shape makes it
        if (video > 0) names.setPadding((width * smallHeight / video + 12 * density).toInt(), 0, (8 * density).toInt(), 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Turned on its side, or made room for the keyboard
        if (changed && animator?.isRunning != true) moveTo(shrink)
    }

    override fun onDraw(canvas: Canvas) {
        back.alpha = 255
        canvas.drawRect(0f, topOf(shrink), width.toFloat(), bottomOf(shrink), back)
    }

    // Everything on the page but the video fades as it goes down
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val more = super.drawChild(canvas, child, drawingTime)
        if (child === webView && shrink > 0f) {
            back.alpha = (shrink / FADED_BY * 255).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, topOf(shrink) + videoHeight * scaleAt(shrink), width.toFloat(), bottomOf(shrink), back)
        }
        return more
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (shrink < 0.99f || watched <= 0f) return
        val bottom = topOf(shrink) + smallHeight
        canvas.drawRect(0f, bottom - 2 * density, width * watched, bottom, line)
    }

    // --- Swipes

    private var downX = 0f
    private var downY = 0f
    private var downShrink = 0f
    private var mayDrag = false
    private var dragging = false
    // Where the finger was lately: when, and how far down
    private val trail = ArrayDeque<Pair<Long, Float>>()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // Around the small player, touches are for the page underneath
            if (place == Place.CLOSED) return false
            if (place == Place.SMALL && (event.y < smallTop || event.y > smallTop + smallHeight)) return false
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_POINTER_DOWN -> mayDrag = false
            MotionEvent.ACTION_MOVE -> if (mayDrag && !dragging) {
                val x = event.x - downX
                val y = event.y - downY
                if (abs(x) > slop && abs(x) > abs(y)) {
                    // Along the seek bar, or across the page
                    mayDrag = false
                } else if (abs(y) > slop * 1.5f && (y > 0 || place == Place.SMALL)) {
                    dragging = true
                    animator?.cancel()
                    // It moves from where the finger is now, without a jump
                    downY += if (y > 0) slop * 1.5f else -slop * 1.5f
                    parent?.requestDisallowInterceptTouchEvent(true)
                    follow(event.y)
                }
            }
        }
        note(event)
        return dragging
    }

    private fun begin(event: MotionEvent) {
        downX = event.x
        downY = event.y
        downShrink = shrink
        dragging = false
        mayDrag = place == Place.SMALL || (place == Place.FULL && !isWide && event.y < videoHeight)
        trail.clear()
    }

    // The page asks for touches it handles itself to be left alone, which would include every swipe on the video
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (!mayDrag) super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return false
        note(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(event.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // A quick swipe can be over before it's seen moving, so where it ended counts too
                if (event.actionMasked == MotionEvent.ACTION_UP) follow(event.y)
                dragging = false
                mayDrag = false
                release(if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0f else speed())
            }
        }
        return true
    }

    private fun note(event: MotionEvent) {
        for (i in 0 until event.historySize) trail.addLast(event.getHistoricalEventTime(i) to event.getHistoricalY(i))
        trail.addLast(event.eventTime to event.y)
        while (trail.size > 2 && event.eventTime - trail[1].first > SPEED_OVER_MS) trail.removeFirst()
    }

    // Pixels a second over the last moment. Android's own tracker guesses at a curve, and with the few
    // points a busy phone reports it can take a swipe down for one going back up.
    private fun speed(): Float {
        val (since, from) = trail.firstOrNull() ?: return 0f
        val (until, to) = trail.last()
        return if (until > since) (to - from) * 1000 / (until - since) else 0f
    }

    private fun follow(y: Float) {
        val moved = y - downY
        val fromSmall = place == Place.SMALL
        val range = if (fromSmall && moved > 0) height - smallTop else smallTop
        moveTo((downShrink + moved / range).coerceIn(0f, if (fromSmall) 2f else 1f))
    }

    private fun release(fling: Float) {
        val fast = 400 * density
        val down = fling > fast
        val up = fling < -fast
        if (shrink > 1f) {
            if (down || (!up && shrink > 1.3f)) close() else { settle(Place.SMALL); animateTo(toShrink = 1f) }
        } else if (down || (!up && shrink > if (place == Place.SMALL) 0.8f else 0.25f)) {
            settle(Place.SMALL)
            animateTo(toShrink = 1f)
        } else {
            settle(Place.FULL)
            animateTo(toShrink = 0f)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onChanged()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        removeCallbacks(hidePoster)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val POSTER_LIMIT_MS = 12_000L
        const val SPEED_OVER_MS = 100L
        const val SHRINKS_FROM = 0.7f
        const val FADED_BY = 0.5f
    }
}
