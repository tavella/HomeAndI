package es.zombielawng.nom.homeandi.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Three bouncing dots shown while waiting for the model's first token
 * (Phase 2.5) — a port of iOS `TypingIndicatorView`: 6pt dots, 4pt spacing,
 * 0.4 s ease-in-out bounce with a 0.15 s stagger, capsule background.
 */
@Composable
fun TypingIndicator(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            repeat(3) { index ->
                val transition = rememberInfiniteTransition(label = "typingDot$index")
                val bounce by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = -4f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 400, delayMillis = index * 150),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "typingDotBounce$index"
                )
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .size(6.dp)
                        .offset(y = bounce.dp)
                        .background(
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(percent = 50)
                        )
                )
            }
        }
    }
}