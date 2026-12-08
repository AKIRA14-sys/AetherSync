package com.aethersync.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPink
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.TextSecondary

@Composable
fun HomeScreen(
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onChat: () -> Unit,
    onSettings: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Logo mark
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .background(
                        Brush.linearGradient(listOf(AccentPurple, AccentCyan)),
                        RoundedCornerShape(26.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "S",
                    color = MaterialTheme.colorScheme.background,
                    fontSize = 46.sp,
                    fontWeight = FontWeight.Black
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "SWIPEDROP",
                fontSize = 44.sp,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground,
                letterSpacing = 2.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Offline. Swipe. Delivered.",
                color = TextSecondary,
                fontSize = 15.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(56.dp))

            FuturisticButton(text = "SEND FILES", color = AccentPurple, onClick = onSend)
            Spacer(modifier = Modifier.height(18.dp))
            FuturisticButton(text = "CONNECT & RECEIVE", color = AccentCyan, onClick = onReceive)
            Spacer(modifier = Modifier.height(18.dp))
            FuturisticButton(text = "CHAT WITH FRIEND", color = AccentPink, onClick = onChat)
            Spacer(modifier = Modifier.height(18.dp))
            FuturisticButton(
                text = "SETTINGS",
                color = MaterialTheme.colorScheme.surface,
                onClick = onSettings
            )
        }
    }
}
