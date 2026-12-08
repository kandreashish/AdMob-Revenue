package com.lavish.admob.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import kotlin.math.roundToInt

/**
 * Smoothly animates a numeric value from its previous value to [targetValue] whenever
 * [targetValue] changes (e.g. when switching time ranges, tabs, or live refreshes).
 *
 * Uses `tnum` (tabular numerals) so digit widths remain constant and text does not jitter
 * horizontally while counting.
 */
@Composable
fun AnimatedNumberText(
    targetValue: Double,
    formatter: (Double) -> String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current,
    durationMillis: Int = 480,
    easing: Easing = FastOutSlowInEasing,
    animateOnInitial: Boolean = false
) {
    var startValue by remember { mutableDoubleStateOf(if (animateOnInitial) 0.0 else targetValue) }
    var endValue by remember { mutableDoubleStateOf(targetValue) }
    var isFirstComposition by remember { mutableStateOf(true) }
    val progress = remember { Animatable(1f) }

    val currentValue = if (progress.value >= 1f) {
        endValue
    } else {
        startValue + (endValue - startValue) * progress.value
    }

    LaunchedEffect(targetValue) {
        if (isFirstComposition) {
            isFirstComposition = false
            if (!animateOnInitial) {
                startValue = targetValue
                endValue = targetValue
                progress.snapTo(1f)
                return@LaunchedEffect
            }
        }
        if (targetValue != endValue || (animateOnInitial && progress.value < 1f)) {
            startValue = currentValue
            endValue = targetValue
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMillis, easing = easing)
            )
        }
    }

    Text(
        text = formatter(currentValue),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
        style = style.copy(fontFeatureSettings = "tnum")
    )
}

/**
 * Convenience overload for integer metrics (e.g. impressions, clicks, percentages).
 */
@Composable
fun AnimatedNumberText(
    targetValue: Int,
    formatter: (Int) -> String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current,
    durationMillis: Int = 480,
    easing: Easing = FastOutSlowInEasing,
    animateOnInitial: Boolean = false
) {
    AnimatedNumberText(
        targetValue = targetValue.toDouble(),
        formatter = { value -> formatter(value.roundToInt()) },
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
        style = style,
        durationMillis = durationMillis,
        easing = easing,
        animateOnInitial = animateOnInitial
    )
}
