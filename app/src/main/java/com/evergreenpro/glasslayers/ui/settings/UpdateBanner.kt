package com.evergreenpro.glasslayers.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.evergreenpro.glasslayers.R
import com.evergreenpro.glasslayers.domain.model.UpdateInfo
import com.evergreenpro.glasslayers.ui.components.GlassContainer
import com.evergreenpro.glasslayers.ui.components.LocalBackdrop
import com.evergreenpro.glasslayers.ui.components.liquid.LiquidButton
import com.evergreenpro.glasslayers.ui.components.pressable
import com.evergreenpro.glasslayers.ui.theme.OnInk
import com.evergreenpro.glasslayers.ui.theme.OnInkMuted
import com.evergreenpro.glasslayers.ui.theme.Positive
import com.evergreenpro.glasslayers.ui.theme.Surface

/** Shown on the home page when GitHub has a newer published release. Tapping it opens that release. */
@Composable
internal fun UpdateBanner(info: UpdateInfo, onInstall: () -> Unit, modifier: Modifier = Modifier) {
    val tint = Positive.copy(alpha = POSITIVE_TINT).compositeOver(Surface)
    GlassContainer(CardShape, modifier.fillMaxWidth().pressable(Role.Button, onInstall), tint = { tint }) {
        Row(
            Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_title), style = MaterialTheme.typography.titleSmall, color = OnInk)
                Text(
                    stringResource(R.string.update_summary, info.version),
                    style = MaterialTheme.typography.bodySmall,
                    color = OnInkMuted
                )
            }
            Spacer(Modifier.width(12.dp))
            LiquidButton(
                onClick = onInstall,
                backdrop = LocalBackdrop.current,
                tint = Positive,
                height = 40.dp,
                horizontalPadding = 18.dp
            ) {
                Text(stringResource(R.string.action_install), style = MaterialTheme.typography.labelLarge, color = Color.White)
            }
        }
    }
}

private const val POSITIVE_TINT = 0.22f
