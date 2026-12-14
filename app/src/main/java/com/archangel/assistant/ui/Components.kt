package com.archangel.assistant.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared shape for every card on the home and help screens. */
internal val CardShape = RoundedCornerShape(20.dp)

/**
 * The app's name under a thin gold halo — the same mark as the launcher icon, so the
 * screen and the icon read as one thing.
 */
@Composable
internal fun HaloTitle(title: String, subtitle: String) {
    val gold = MaterialTheme.colorScheme.primary
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Canvas(modifier = Modifier.size(width = 72.dp, height = 18.dp)) {
            val stroke = 2.dp.toPx()
            drawOval(
                color = gold,
                topLeft = Offset(stroke, stroke),
                size = Size(size.width - stroke * 2, size.height - stroke * 2),
                style = Stroke(width = stroke),
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Light,
            letterSpacing = 6.sp,
            color = gold,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A small all-caps-style heading that separates groups of cards. */
@Composable
internal fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
    )
}

/**
 * One setup step: a status mark, what it is, why it is needed, and on the right either
 * the button that does it or a quiet "done". The status mark is the point — the list is
 * scanned for what is still missing, so a finished step must look finished at a glance.
 */
@Composable
internal fun StepCard(
    title: String,
    body: String,
    done: Boolean,
    trailing: @Composable () -> Unit,
    below: @Composable () -> Unit = {},
) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StatusMark(done)
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                trailing()
            }
            below()
        }
    }
}

/** A filled gold disc with a tick when done; an empty ring when not. */
@Composable
private fun StatusMark(done: Boolean) {
    val gold = MaterialTheme.colorScheme.primary
    val base = Modifier.size(26.dp).let {
        if (done) it.background(gold, CircleShape)
        else it.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
    }
    Box(modifier = base, contentAlignment = Alignment.Center) {
        if (done) {
            Text(
                "✓",
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** The right-hand label of a finished step. */
@Composable
internal fun DoneLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
