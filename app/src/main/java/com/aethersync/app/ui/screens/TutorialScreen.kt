package com.aethersync.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.GlassWhite
import com.aethersync.app.ui.theme.SuccessGreen

private data class TutorialStep(
    val title: String,
    val body: String
)

private val steps = listOf(
    TutorialStep(
        title = "1 · HOST & SCAN",
        body = "One phone taps HOST and shows a QR code (or a 6-digit code). " +
            "The other taps JOIN and scans it — no internet needed."
    ),
    TutorialStep(
        title = "2 · BOTH ACCEPT",
        body = "Both phones see each other's name and tap ACCEPT. " +
            "The connection is private and encrypted end-to-end — " +
            "only these two devices hold the key."
    ),
    TutorialStep(
        title = "3 · SWIPE UP TO SEND",
        body = "Pick photos, videos or any file, preview them by swiping " +
            "left/right, then swipe the card UP — or tap SEND ALL. " +
            "The file lands on the other phone. Works both ways at once!"
    )
)

/**
 * Stage 6: three-step illustrated guide. Shown on first launch (with Skip)
 * and re-watchable any time from Settings → How it works.
 */
@Composable
fun TutorialScreen(onFinished: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    val last = page == steps.lastIndex

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "HOW SWIPEDROP WORKS",
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 18.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.5.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        Caption(text = "Two phones · one image · zero internet")
        Spacer(modifier = Modifier.height(24.dp))

        // Illustration: two little phones acting out the step.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhoneGlyph(step = page, side = 0)
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = if (page == 2) "⬆" else "→",
                color = AccentCyan,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black
            )
            Spacer(modifier = Modifier.width(14.dp))
            PhoneGlyph(step = page, side = 1)
        }

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = steps[page].title,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = steps[page].body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.weight(1f))

        // Page dots.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            steps.indices.forEach { i ->
                Box(
                    modifier = Modifier
                        .size(if (i == page) 10.dp else 8.dp)
                        .background(
                            if (i == page) AccentCyan else GlassWhite,
                            CircleShape
                        )
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        FuturisticButton(
            text = if (last) "GET STARTED" else "NEXT",
            color = if (last) SuccessGreen else AccentPurple,
            onClick = {
                if (last) onFinished() else page += 1
            }
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (!last) {
            Text(
                text = "SKIP",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .background(GlassWhite, RoundedCornerShape(10.dp))
                    .clickable(onClick = onFinished)
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            )
        } else {
            Spacer(modifier = Modifier.height(46.dp))
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

/** A minimal phone drawing whose contents change per tutorial step. */
@Composable
private fun PhoneGlyph(step: Int, side: Int) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .height(170.dp)
            .background(
                MaterialTheme.colorScheme.surface,
                RoundedCornerShape(16.dp)
            )
            .border(2.dp, if (side == 0) AccentPurple else AccentCyan, RoundedCornerShape(16.dp))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // "screen" content per step
        val content = when (step) {
            0 -> if (side == 0) "▦\nQR" else "📷\nSCAN"
            1 -> "✓\nACCEPT"
            2 -> if (side == 0) "🖼\n⬆" else "🖼\n✓"
            else -> ""
        }
        Text(
            text = content,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = 20.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        // home indicator
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(4.dp)
                .background(GlassWhite, CircleShape)
        )
    }
}
