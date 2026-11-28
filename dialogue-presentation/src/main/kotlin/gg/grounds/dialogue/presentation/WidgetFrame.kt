package gg.grounds.dialogue.presentation

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.text.ResolvedText
import java.time.Duration

/** Explicit interaction metadata; visual scaling never mutates hit rectangles. */
public class WidgetFrame(
    /** Semantic view associated with this frame. */
    @get:JvmName("semantic") public val semantic: DialogueView,
    widgets: List<Widget>,
    /** Font asset fingerprint used by this frame. */
    @get:JvmName("fontPin") public val fontPin: String,
    /** Visual theme associated with this frame. */
    @get:JvmName("theme") public val theme: DialogueTheme,
    /** Backdrop metadata, or null when absent. */
    @get:JvmName("chrome") public val chrome: Chrome?,
    /** Overflow metadata, or null when absent. */
    @get:JvmName("scrollbar") public val scrollbar: Scrollbar?,
) {
    /** Unmodifiable snapshot of the supplied widgets. */
    @get:JvmName("widgets") public val widgets: List<Widget> = java.util.List.copyOf(widgets)

    public constructor(
        semantic: DialogueView,
        widgets: List<Widget>,
        fontPin: String,
        theme: DialogueTheme,
        chrome: Chrome?,
    ) : this(semantic, widgets, fontPin, theme, chrome, null)

    public constructor(
        semantic: DialogueView,
        widgets: List<Widget>,
        fontPin: String,
        theme: DialogueTheme,
    ) : this(semantic, widgets, fontPin, theme, null)

    public constructor(
        semantic: DialogueView,
        widgets: List<Widget>,
        fontPin: String,
        themeId: String,
    ) : this(semantic, widgets, fontPin, DialogueTheme(themeId, emptyMap(), 1.0, Duration.ZERO))

    /** Union includes negative coordinates, e.g. choices to the left of the speaker. */
    public fun canvasBounds(): Rect {
        val rects = ArrayList<Rect>()
        widgets.forEach { rects.add(it.bounds) }
        chrome?.let { rects.add(it.bounds) }
        scrollbar?.let {
            rects.add(it.track)
            it.buttons.forEach { button -> rects.add(button.bounds) }
        }
        if (rects.isEmpty()) return Rect(0.0, 0.0, 0.0, 0.0)
        val left = rects.minOf { it.x }
        val top = rects.minOf { it.y }
        val right = rects.maxOf { it.x + it.width }
        val bottom = rects.maxOf { it.y + it.height }
        return Rect(left, top, right - left, bottom - top)
    }

    /** Returns the ID of this frame's theme, including host-defined or built-in factory IDs. */
    public fun themeId(): String = theme.id

    override fun equals(other: Any?): Boolean =
        other is WidgetFrame &&
            semantic == other.semantic &&
            widgets == other.widgets &&
            fontPin == other.fontPin &&
            theme == other.theme &&
            chrome == other.chrome &&
            scrollbar == other.scrollbar

    override fun hashCode(): Int =
        (((((semantic.hashCode() * 31 + widgets.hashCode()) * 31 + fontPin.hashCode()) * 31 +
            theme.hashCode()) * 31 + (chrome?.hashCode() ?: 0)) * 31 + (scrollbar?.hashCode() ?: 0))

    override fun toString(): String =
        "WidgetFrame[semantic=$semantic, widgets=$widgets, fontPin=$fontPin, theme=$theme, chrome=$chrome, scrollbar=$scrollbar]"

    /** Shared backdrop metadata, independent of a concrete game/client API. */
    @JvmRecord
    public data class Chrome(val key: String, val bounds: Rect, val baseline: Double) {
        init {
            require(baseline.isFinite()) { "Invalid chrome baseline" }
        }
    }

    public enum class NavigationDirection {
        PREVIOUS,
        NEXT,
    }

    /** Page offsets browse presentation only; the legacy choice target constructor is retained. */
    @JvmRecord
    public data class NavigationButton(
        val direction: NavigationDirection,
        val bounds: Rect,
        val choiceId: String?,
        val pageStart: Int?,
    ) {
        public constructor(
            direction: NavigationDirection,
            bounds: Rect,
            choiceId: String?,
        ) : this(direction, bounds, choiceId, null)

        init {
            require(pageStart == null || (pageStart >= 0 && choiceId == null)) {
                "Invalid navigation page"
            }
            require(choiceId == null || choiceId.isNotBlank()) { "Invalid navigation choice" }
        }

        /**
         * Returns whether this navigation control has a semantic choice ID or a presentation page
         * offset.
         */
        public fun enabled(): Boolean = choiceId != null || pageStart != null

        public companion object {
            /**
             * Creates a presentation-page control. A null start creates a disabled control; a
             * negative start fails the existing constructor validation. It does not authorize
             * semantic input.
             */
            @JvmStatic
            public fun page(
                direction: NavigationDirection,
                bounds: Rect,
                start: Int?,
            ): NavigationButton = NavigationButton(direction, bounds, null, start)
        }
    }

    /** Overflow indicator and optional page controls in the shared layout coordinate system. */
    public class Scrollbar(
        /** Scrollbar track in shared layout coordinates. */
        @get:JvmName("track") public val track: Rect,
        /** Scrollbar thumb in shared layout coordinates. */
        @get:JvmName("thumb") public val thumb: Rect,
        buttons: List<NavigationButton>,
    ) {
        /** Unmodifiable snapshot of the optional page navigation buttons. */
        @get:JvmName("buttons")
        public val buttons: List<NavigationButton> = java.util.List.copyOf(buttons)

        public constructor(track: Rect, thumb: Rect) : this(track, thumb, emptyList())

        init {
            require(
                buttons.size <= 2 && buttons.map { it.direction }.distinct().size == buttons.size
            ) {
                "Duplicate navigation direction"
            }
            require(
                track.width > 0 &&
                    track.height > 0 &&
                    thumb.width == track.width &&
                    thumb.height > 0 &&
                    thumb.x == track.x &&
                    thumb.y >= track.y &&
                    thumb.y + thumb.height <= track.y + track.height
            ) {
                "Invalid scrollbar"
            }
        }

        override fun equals(other: Any?): Boolean =
            other is Scrollbar &&
                track == other.track &&
                thumb == other.thumb &&
                buttons == other.buttons

        override fun hashCode(): Int =
            (track.hashCode() * 31 + thumb.hashCode()) * 31 + buttons.hashCode()

        override fun toString(): String = "Scrollbar[track=$track, thumb=$thumb, buttons=$buttons]"
    }

    public enum class Kind {
        SPEAKER,
        TEXT,
        CHOICE,
        HINT,
        SCROLLBAR,
    }

    @JvmRecord
    public data class Rect(val x: Double, val y: Double, val width: Double, val height: Double) {
        init {
            require(
                x.isFinite() &&
                    y.isFinite() &&
                    width.isFinite() &&
                    height.isFinite() &&
                    width >= 0 &&
                    height >= 0
            ) {
                "Invalid rectangle"
            }
        }

        /**
         * Tests inclusive rectangle bounds in shared layout coordinates; this does not perform
         * world projection, line-of-sight checks or semantic input authorization.
         */
        public fun contains(px: Double, py: Double): Boolean =
            px >= x && px <= x + width && py >= y && py <= y + height
    }

    @JvmRecord
    public data class Widget(
        val id: String,
        val kind: Kind,
        val bounds: Rect,
        val textBounds: Rect,
        val text: ResolvedText,
        val layout: TextLayout.TextLayoutResult,
        val visibleGraphemes: Int,
        val selected: Boolean,
        val enabled: Boolean,
        val visualScale: Double,
        val transition: Duration,
        val choiceId: String?,
    ) {
        /** Returns this widget's authored hit rectangle in shared layout coordinates. */
        public fun hitRect(): Rect = bounds
    }
}
