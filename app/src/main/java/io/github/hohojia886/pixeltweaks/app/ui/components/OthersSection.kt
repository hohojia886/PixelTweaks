package io.github.hohojia886.pixeltweaks.app.ui.components

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.hohojia886.pixeltweaks.R
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ProcessHealthReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val HealthOkColor = Color(0xFF34A853)
private val HealthWarnColor = Color(0xFFF9AB00)

/**
 * Card displaying language selection, GitHub link, system build information, and hook health.
 */
@Composable
fun OthersCard(
    currentLanguageTag: String,
    onLanguageSelected: (String) -> Unit,
    hookHealthReportsFlow: StateFlow<Map<String, ProcessHealthReport>> = remember { MutableStateFlow(emptyMap()) },
    onRefreshHookHealth: (clearExisting: Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var showLanguageDialog by remember { mutableStateOf(false) }

    val languages = listOf(
        "" to stringResource(R.string.lang_system_default),
        "ms" to "Bahasa Melayu",
        "cs" to "Čeština",
        "de" to "Deutsch",
        "en" to "English",
        "es" to "Español",
        "fr" to "Français",
        "it" to "Italiano",
        "hu" to "Magyar",
        "nl" to "Nederlands",
        "pl" to "Polski",
        "pt" to "Português",
        "ro" to "Română",
        "sv" to "Svenska",
        "ja" to "日本語",
        "zh-Hans" to "简体中文",
        "zh-Hant" to "繁體中文",
        "ko" to "한국어",
        "hi" to "हिन्दी",
        "ta" to "தமிழ்",
    )

    val currentLabel = languages.firstOrNull { it.first == currentLanguageTag }?.second
        ?: languages.first().second

    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showLanguageDialog = true }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = AppIcons.Language,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.language_settings),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val intent = Intent(Intent.ACTION_VIEW, "https://github.com/hohojia886/PixelTweaks".toUri())
                    context.startActivity(intent)
                }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = AppIcons.Code,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.github_repository),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.github_repository_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.system_build_number),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = Build.DISPLAY,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        HookHealthRow(
            hookHealthReportsFlow = hookHealthReportsFlow,
            onRefreshHookHealth = onRefreshHookHealth,
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.language_settings),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
                ) {
                    languages.forEach { (tag, label) ->
                        val isSelected = (tag == currentLanguageTag)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .selectable(
                                    selected = isSelected,
                                    onClick = {
                                        showLanguageDialog = false
                                        onLanguageSelected(tag)
                                    },
                                    role = Role.RadioButton,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = isSelected, onClick = null)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun HookHealthRow(
    hookHealthReportsFlow: StateFlow<Map<String, ProcessHealthReport>>,
    onRefreshHookHealth: (clearExisting: Boolean) -> Unit,
) {
    // Collect here so incoming IPC reports only recompose this row and dialog.
    val reports by hookHealthReportsFlow.collectAsState()
    var showHealthDialog by remember { mutableStateOf(false) }

    val trippedCount = reports.values.sumOf { it.trippedCount }
    val healthyCount = reports.values.sumOf { it.healthyCount }

    val (summaryText, summaryColor, iconTint) = when {
        reports.isEmpty() -> Triple(
            stringResource(R.string.hook_health_no_reports),
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.primary,
        )
        trippedCount > 0 -> Triple(
            stringResource(R.string.hook_health_tripped_summary, trippedCount, healthyCount, reports.size),
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error,
        )
        else -> Triple(
            stringResource(R.string.hook_health_healthy_summary, healthyCount, reports.size),
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                onRefreshHookHealth(false)
                showHealthDialog = true
            }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = AppIcons.BugReport,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.hook_health_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = summaryColor,
                fontWeight = FontWeight.Medium,
            )
        }
    }

    if (showHealthDialog) {
        HookHealthDialog(
            reports = reports,
            onRefresh = { onRefreshHookHealth(true) },
            onDismiss = { showHealthDialog = false },
        )
    }
}

@Composable
private fun HookHealthDialog(
    reports: Map<String, ProcessHealthReport>,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val orderedReports = remember(reports) {
        reports.values.sortedWith(compareBy({ processSortRank(it.processName) }, { it.processName }))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.hook_health_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (orderedReports.isEmpty()) {
                    Text(
                        text = stringResource(R.string.hook_health_empty_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    orderedReports.forEachIndexed { processIndex, report ->
                        if (processIndex > 0) {
                            Spacer(modifier = Modifier.height(12.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        Text(
                            text = formatProcessHeader(report.processName),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        val sortedSnapshots = remember(report.snapshots) {
                            report.snapshots.sortedWith(
                                compareByDescending<io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthSnapshot> { it.circuitOpen }
                                    .thenByDescending { it.totalFailures > 0L }
                                    .thenBy { it.featureName }
                            )
                        }
                        sortedSnapshots.forEach { snap ->
                            val dotColor = when {
                                snap.circuitOpen -> MaterialTheme.colorScheme.error
                                snap.totalFailures > 0L -> HealthWarnColor
                                else -> HealthOkColor
                            }
                            val statusText = when {
                                snap.circuitOpen -> stringResource(R.string.hook_health_status_tripped, snap.totalFailures)
                                snap.totalFailures > 0L -> stringResource(R.string.hook_health_status_ok_errors, snap.totalFailures)
                                else -> stringResource(R.string.hook_health_status_ok)
                            }
                            val statusColor = when {
                                snap.circuitOpen -> MaterialTheme.colorScheme.error
                                snap.totalFailures > 0L -> MaterialTheme.colorScheme.onSurface
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                    )
                                    Text(
                                        text = snap.featureName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = statusColor,
                                    )
                                }
                                if (!snap.lastError.isNullOrBlank()) {
                                    Text(
                                        text = snap.lastError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (snap.circuitOpen) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 16.dp, top = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onRefresh) {
                Text(text = stringResource(R.string.hook_health_refresh))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.ok))
            }
        },
    )
}

private fun processSortRank(processName: String): Int = when (processName) {
    "android" -> 0
    IpcContract.SYSTEMUI_PACKAGE -> 1
    in IpcContract.LAUNCHER_PACKAGES -> 2
    else -> 3
}

private fun formatProcessHeader(processName: String): String = when (processName) {
    "android" -> "System Framework (android)"
    IpcContract.SYSTEMUI_PACKAGE -> "SystemUI ($processName)"
    in IpcContract.LAUNCHER_PACKAGES -> "Pixel Launcher ($processName)"
    else -> processName
}
