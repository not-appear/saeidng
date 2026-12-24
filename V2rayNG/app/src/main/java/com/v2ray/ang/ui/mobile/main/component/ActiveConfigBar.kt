package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R

/**
 * SaeidNG: the always-visible active-config bar, the phone counterpart of
 * SaeidN's «کانفیگ فعال: … — اشتراک: …» indicator. The selected config is
 * otherwise only marked (blue name + checkmark) inside its own group, so while
 * another group is on screen there is no way to tell which config from which
 * subscription is active. This thin strip under the group tabs names it at all
 * times; tapping it jumps to the config (its group tab, scrolled into view)
 * through the same locate path as the overflow menu's "Find selected
 * configuration". With nothing selected it stays visible with its
 * no-selection text, so the layout does not jump when a selection appears.
 */
@Composable
fun ActiveConfigBar(
    selectedServerRemarks: String?,
    selectedSubscriptionRemarks: String?,
    onGoToActiveConfig: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val hasSelection = selectedServerRemarks != null
    val label = when {
        selectedServerRemarks == null -> stringResource(R.string.active_config_none)
        selectedSubscriptionRemarks == null -> stringResource(
            R.string.active_config_label_no_subscription,
            selectedServerRemarks
        )
        else -> stringResource(
            R.string.active_config_label,
            selectedServerRemarks,
            selectedSubscriptionRemarks
        )
    }
    val goToDescription = stringResource(R.string.acc_go_to_active_config)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (hasSelection) {
                    Modifier
                        .clickable { onGoToActiveConfig() }
                        .semantics { contentDescription = goToDescription }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_fab_check),
            contentDescription = null,
            tint = if (hasSelection) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (hasSelection) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (hasSelection) colors.primary else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (hasSelection) {
            Text(
                text = "›",
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurfaceVariant
            )
        }
    }
}
