package com.skatingcoach.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.R

/** A preblurred decorative layer: no runtime blur and no input or accessibility targets. */
@Composable
internal fun BoxScope.BaikalWorkspaceBackdrop() {
    Box(Modifier.matchParentSize()) {
        Image(
            painter = painterResource(R.drawable.baikal_winter_frost),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.80f)))
    }
}

@Composable
internal fun BaikalGlassCard(
    containerColor: Color,
    borderColor: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))) {
        Image(
            painter = painterResource(R.drawable.baikal_winter),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        SkatingCard(
            containerColor = containerColor.copy(alpha = 0.88f),
            borderColor = borderColor,
            cornerRadius = 14.dp,
            content = content,
        )
    }
}
