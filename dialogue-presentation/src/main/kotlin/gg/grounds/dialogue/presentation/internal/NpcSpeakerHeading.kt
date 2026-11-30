package gg.grounds.dialogue.presentation.internal

import gg.grounds.dialogue.core.InternalDialogueApi
import gg.grounds.dialogue.core.text.Graphemes
import gg.grounds.dialogue.core.text.ResolvedText
import gg.grounds.dialogue.presentation.FontMetrics
import gg.grounds.dialogue.presentation.LayoutProfile
import gg.grounds.dialogue.presentation.WidgetFrame
import java.time.Duration
import kotlin.math.max

/** Implementation bridge shared by native encoding and the internal panel composer. */
@InternalDialogueApi
public object NpcSpeakerHeading {
    public fun compose(
        speaker: String,
        localeTag: String,
        metrics: FontMetrics,
        profile: LayoutProfile,
        transition: Duration,
    ): WidgetFrame.Widget {
        val name = ResolvedText(speaker, localeTag)
        val font = layout(name, metrics, profile.width - 2 * profile.padding, 1)
        val width = max(font.width + 2 * profile.padding, 40.0)
        val height = metrics.lineHeight() + profile.padding
        val x = (profile.width - width) / 2
        val y = -height - profile.gap
        return WidgetFrame.Widget(
            "speaker",
            WidgetFrame.Kind.SPEAKER,
            WidgetFrame.Rect(x, y, width, height),
            WidgetFrame.Rect(
                x + (width - font.width) / 2,
                y + (height - font.height) / 2,
                font.width,
                font.height,
            ),
            name,
            font,
            Graphemes.split(name.plain).size,
            false,
            true,
            1.0,
            transition,
            null,
        )
    }
}
