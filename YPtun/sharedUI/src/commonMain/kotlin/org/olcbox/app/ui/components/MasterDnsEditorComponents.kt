package org.olcbox.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.olcbox.app.data.model.MasterDnsConfig

private val SMART_POOL_SIZE_OPTIONS = listOf(6, 10, 16)

/**
 * Resolver & Smart Pool editor shared by both MasterDNS location editors:
 * offers a one-tap **Авто (Smart Pool)** mode (`resolvers = "auto"`) with zero manual IPs, or a
 * **Свои / DoT / DoH** mode for custom UDP/TCP/DoT/DoH lists and direct VPS endpoints.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MasterDnsResolversEditor(
    config: MasterDnsConfig,
    enabled: Boolean,
    onChange: ((MasterDnsConfig) -> MasterDnsConfig) -> Unit,
) {
    val s = org.olcbox.app.ui.i18n.LocalStrings.current
    val initiallyPureAuto = remember {
        val list = config.resolverList()
        list.size == 1 && list.first().equals(MasterDnsConfig.AUTO_RESOLVER, ignoreCase = true)
    }
    var manualTab by remember { mutableStateOf(!initiallyPureAuto) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = s.mdnsResolversTitle,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = !manualTab,
                onClick = {
                    manualTab = false
                    onChange { cur ->
                        val nextResolvers = if (cur.hasAutoResolver() && cur.resolverList().size > 1) {
                            cur.resolvers
                        } else {
                            MasterDnsConfig.AUTO_RESOLVER
                        }
                        cur.copy(
                            resolvers = nextResolvers,
                            smartPool = true,
                        )
                    }
                },
                enabled = enabled,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(s.mdnsModeAuto, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
            FilterChip(
                selected = manualTab,
                onClick = {
                    manualTab = true
                    onChange { cur ->
                        val remaining = cur.resolverList()
                            .filterNot { it.equals(MasterDnsConfig.AUTO_RESOLVER, ignoreCase = true) }
                        cur.copy(
                            resolvers = remaining.joinToString(", "),
                            smartPool = if (remaining.any { it.contains("://") }) true else cur.smartPool,
                        )
                    }
                },
                enabled = enabled,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(s.mdnsModeCustom, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }

        if (manualTab) {
            OutlinedTextField(
                value = config.resolvers,
                onValueChange = { v -> onChange { it.copy(resolvers = v) } },
                label = { Text(s.mdnsResolversFieldLabel) },
                placeholder = { Text("1.1.1.1, dot://dns.google:853, https://1.1.1.1/dns-query") },
                supportingText = {
                    Text(s.mdnsResolversFieldHint)
                },
                enabled = enabled,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )

            val schemeRequired = config.hasAutoResolver() || config.hasPoolSchemeResolver()
            val poolEnabled = config.usesSmartPool()
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.mdnsSmartPoolTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (schemeRequired) s.mdnsSmartPoolReqHint else s.mdnsSmartPoolOptHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = poolEnabled,
                        onCheckedChange = { checked ->
                            onChange { it.copy(smartPool = checked) }
                        },
                        enabled = enabled && !schemeRequired,
                    )
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = s.mdnsAutoActiveTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = s.mdnsAutoActiveDescFmt.replace("%s", "${config.smartPoolWant.coerceIn(1, 50)}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = s.mdnsAutoActiveNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    )
                }
            }
        }

        if (config.usesSmartPool()) {
            SmartPoolControlsCard(
                config = config,
                enabled = enabled,
                showCountry = !manualTab || config.hasAutoResolver(),
                onChange = onChange,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartPoolControlsCard(
    config: MasterDnsConfig,
    enabled: Boolean,
    showCountry: Boolean,
    onChange: ((MasterDnsConfig) -> MasterDnsConfig) -> Unit,
) {
    val s = org.olcbox.app.ui.i18n.LocalStrings.current
    val lbOptions = listOf(
        MasterDnsConfig.SMART_POOL_LB_AUTO to s.mdnsLbAuto,
        MasterDnsConfig.SMART_POOL_LB_LOWEST_LATENCY to s.mdnsLbLowestLatency,
        MasterDnsConfig.SMART_POOL_LB_ROUND_ROBIN to s.mdnsLbRoundRobin,
        MasterDnsConfig.SMART_POOL_LB_WEIGHTED to s.mdnsLbWeighted,
    )
    val activeLb = MasterDnsConfig.normalizeSmartPoolLb(config.smartPoolLoadBalance)
    val activeWant = config.smartPoolWant.coerceIn(1, 50)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = s.mdnsLbTitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                lbOptions.forEach { (value, label) ->
                    FilterChip(
                        selected = activeLb == value,
                        onClick = { onChange { it.copy(smartPoolLoadBalance = value) } },
                        enabled = enabled,
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            Text(
                text = s.mdnsPoolSizeTitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SMART_POOL_SIZE_OPTIONS.forEach { size ->
                    FilterChip(
                        selected = activeWant == size,
                        onClick = { onChange { it.copy(smartPoolWant = size) } },
                        enabled = enabled,
                        label = { Text("$size", maxLines = 1) },
                    )
                }
            }

            if (showCountry) {
                OutlinedTextField(
                    value = config.smartPoolCountry,
                    onValueChange = { raw ->
                        val cleaned = raw.uppercase().filter { it.isLetter() }.take(2)
                        onChange { it.copy(smartPoolCountry = cleaned) }
                    },
                    label = { Text(s.mdnsCountryLabel) },
                    placeholder = { Text(s.mdnsCountryPlaceholder) },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
