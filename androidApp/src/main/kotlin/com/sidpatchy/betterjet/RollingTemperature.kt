// SPDX-License-Identifier: GPL-3.0-only
package com.sidpatchy.betterjet

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp

private data class TemperatureFrame(val display: String, val step: Int?)
private data class Glyph(val char: Char, val x: Float, val layout: TextLayoutResult)

/**
 * At most two labels are drawn, with cached glyph layouts. Animation frames
 * invalidate only the draw phase, rather than composing and measuring a
 * separate AnimatedContent subtree for each rolling digit.
 */
@Composable
internal fun RollingTemperature(display: String, step: Int?, celsius: Boolean, color: Color,
                                casino: Boolean = false) {
    val frame = TemperatureFrame(display, step)
    var incoming by remember(celsius) { mutableStateOf(frame) }
    var outgoing by remember(celsius) { mutableStateOf(frame) }
    val progress = remember(celsius) { Animatable(1f) }
    val measurer = rememberTextMeasurer(cacheSize = 32)

    LaunchedEffect(frame, casino, celsius) {
        val previous = incoming
        if (previous.display == display || previous.step == null || step == null) {
            incoming = frame
            outgoing = frame
            progress.snapTo(1f)
        } else {
            outgoing = previous
            incoming = frame
            progress.snapTo(0f)
            progress.animateTo(1f, tween(if (casino) 240 else 135, easing = FastOutSlowInEasing))
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val fontSize = minOf(68f, maxWidth.value / (if (celsius) 2.75f else 2.25f) / density.fontScale)
        val height = with(density) { (fontSize * 1.18f).sp.toDp() }
        val style = remember(fontSize, casino) {
            TextStyle(
                fontSize = fontSize.sp,
                lineHeight = (fontSize * 1.18f).sp,
                fontWeight = if (casino) FontWeight.Black else FontWeight.Light,
                fontFeatureSettings = "tnum",
                shadow = if (casino) Shadow(Color(0x66FFB347), blurRadius = 8f) else null,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(height)
                .clearAndSetSemantics { contentDescription = "Target temperature $display" }
                .drawWithCache {
                    fun glyphs(text: String): Map<Int, Glyph> {
                        val layouts = text.map { measurer.measure(it.toString(), style, softWrap = false) }
                        var x = (size.width - layouts.sumOf { it.size.width }) / 2f
                        return text.mapIndexed { index, char ->
                            val layout = layouts[index]
                            val glyph = Glyph(char, x, layout)
                            x += layout.size.width
                            (text.length - index) to glyph
                        }.toMap()
                    }

                    val old = glyphs(outgoing.display)
                    val next = glyphs(incoming.display)
                    val slots = (old.keys + next.keys).sorted()
                    val direction = if ((incoming.step ?: 0) >= (outgoing.step ?: 0)) 1 else -1
                    val travel = size.height * if (casino) 0.55f else 0.28f
                    onDrawBehind {
                        val fraction = progress.value
                        fun render(glyph: Glyph, x: Float, offsetY: Float, alpha: Float) {
                            if (alpha <= 0f) return
                            drawText(
                                glyph.layout, color = color, alpha = alpha,
                                topLeft = Offset(x, (size.height - glyph.layout.size.height) / 2 + offsetY),
                            )
                        }
                        clipRect {
                            for (slot in slots) {
                                val before = old[slot]
                                val after = next[slot]
                                if (before != null && after != null && before.char == after.char) {
                                    render(after, before.x + (after.x - before.x) * fraction, 0f, 1f)
                                } else {
                                    before?.let { render(it, it.x, -direction * travel * fraction, 1f - fraction) }
                                    after?.let { render(it, it.x, direction * travel * (1 - fraction), fraction) }
                                }
                            }
                        }
                    }
                },
        )
    }
}
