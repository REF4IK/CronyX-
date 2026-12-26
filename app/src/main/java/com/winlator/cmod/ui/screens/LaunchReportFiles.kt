package com.winlator.cmod.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.core.LaunchReportLogRouter.Folder
import com.winlator.cmod.ui.components.*

internal fun Folder.label() = when (this) {
    Folder.ROOT -> R.string.launch_report_overview
    Folder.SYSTEM -> R.string.launch_report_device
    Folder.RUNTIME -> R.string.launch_report_runtime
    Folder.GRAPHICS -> R.string.launch_report_graphics
    Folder.PERFORMANCE -> R.string.launch_report_performance
    Folder.LOGS -> R.string.launch_report_logs
    Folder.EVENTS -> R.string.launch_report_events
    Folder.DIAGNOSTICS -> R.string.launch_report_diagnostics
}

private fun Folder.icon(): ImageVector = when (this) {
    Folder.ROOT -> Icons.Filled.Description
    Folder.SYSTEM -> Icons.Filled.PhoneAndroid
    Folder.RUNTIME -> Icons.Filled.Memory
    Folder.GRAPHICS -> Icons.Filled.Monitor
    Folder.PERFORMANCE -> Icons.Filled.Speed
    Folder.LOGS -> Icons.Filled.Terminal
    Folder.EVENTS -> Icons.Filled.Timeline
    Folder.DIAGNOSTICS -> Icons.Filled.BugReport
}

@Composable
internal fun ReportCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(GlassFieldShape).background(glassCardFill())
        .border(glassCardBorder(), GlassFieldShape), content = content)
}

/** Shared by the session's Files tab and the file switcher inside the viewer. */
@Composable
internal fun ReportFolders(files: List<String>, selected: String? = null, open: (String) -> Unit) {
    val groups = remember(files) { files.groupBy { Folder.of(it) } }
    var expanded by rememberSaveable(selected) { mutableStateOf(selected?.let { Folder.of(it) }) }
    for (folder in Folder.values()) {
        val names = groups[folder] ?: continue
        val root = folder == Folder.ROOT
        val visible = root || folder == expanded
        ReportCard {
            if (!root) {
                val state = stringResource(if (visible) R.string.launch_report_expanded else R.string.launch_report_collapsed)
                Row(Modifier.fillMaxWidth().semantics { stateDescription = state }
                    .clickable { expanded = if (visible) null else folder }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassIconBadge(folder.icon(), tint = glassAccent(), size = 38.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(folder.label()), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(folder.directory + "/", style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                    }
                    Text(names.size.toString(), style = MaterialTheme.typography.labelLarge, color = glassValueColor())
                    Icon(if (visible) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = glassValueColor())
                }
            }
            if (visible) names.forEachIndexed { index, name ->
                if (!root || index > 0) GlassDivider(insetStart = 14.dp)
                val current = name == selected
                Row(Modifier.fillMaxWidth().background(if (current) glassAccent().copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { open(name) }.heightIn(min = 48.dp).padding(start = if (root) 16.dp else 28.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(when {
                        name.endsWith(".csv") -> Icons.Filled.TableChart
                        name.endsWith(".json") -> Icons.Filled.Code
                        name == "DIAGNOSIS.txt" -> Icons.Filled.Troubleshoot
                        else -> Icons.Filled.Description
                    }, null, tint = if (root || current) glassAccent() else glassDescColor(), modifier = Modifier.size(20.dp))
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (current) Icon(Icons.Filled.Check, null, tint = glassAccent()) else GlassChevron()
                }
            }
        }
    }
}
