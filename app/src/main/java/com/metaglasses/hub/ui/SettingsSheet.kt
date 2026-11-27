package com.metaglasses.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.metaglasses.hub.core.data.HubSettings
import com.metaglasses.hub.core.data.WakeTriggerMode

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HubSettingsSheet(
    settings: HubSettings,
    onSave: (HubSettings) -> Unit,
    onDismiss: () -> Unit
) {
    var wakeMode by remember(settings) { mutableStateOf(settings.wakeMode) }
    var wakePhrase by remember(settings) { mutableStateOf(settings.wakePhrase) }
    var autoSleepOnDoff by remember(settings) { mutableStateOf(settings.autoSleepOnDoff) }
    var geminiApiKey by remember(settings) { mutableStateOf(settings.geminiApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var qaModel by remember(settings) { mutableStateOf(settings.qaModel) }
    var liveModel by remember(settings) { mutableStateOf(settings.liveModel) }
    var liveVoice by remember(settings) { mutableStateOf(settings.liveVoice) }
    var keepServerUrl by remember(settings) { mutableStateOf(settings.keepServerUrl) }
    var keepListTitle by remember(settings) { mutableStateOf(settings.keepListTitle) }
    var mapsOnlyWearing by remember(settings) { mutableStateOf(settings.mapsOnlySpeakWhenWearing) }
    var githubOwner by remember(settings) { mutableStateOf(settings.githubOwner) }
    var githubToken by remember(settings) { mutableStateOf(settings.githubToken) }
    var showGitHubToken by remember { mutableStateOf(false) }
    var autoDiscoverRepos by remember(settings) { mutableStateOf(settings.autoDiscoverGitHubApps) }
    var autoCheckUpdates by remember(settings) { mutableStateOf(settings.autoCheckUpdatesOnLaunch) }
    var extraUpdateRepos by remember(settings) { mutableStateOf(settings.extraUpdateRepos) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Meta Glasses Hub Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "Voice Wake Trigger",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            WakeTriggerMode.entries.forEach { mode ->
                FilterChip(
                    selected = wakeMode == mode,
                    onClick = { wakeMode = mode },
                    label = { Text(mode.label) }
                )
            }

            OutlinedTextField(
                value = wakePhrase,
                onValueChange = { wakePhrase = it },
                label = { Text("Custom Wake Phrase") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HubSettings.WAKE_PHRASE_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = wakePhrase.equals(preset, ignoreCase = true),
                        onClick = { wakePhrase = preset },
                        label = { Text(preset) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Sleep When Glasses Removed", fontWeight = FontWeight.Medium)
                    Text(
                        "Stops camera & mic when DonState is DOFFED or hinges close.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = autoSleepOnDoff, onCheckedChange = { autoSleepOnDoff = it })
            }

            HorizontalDivider()

            Text(
                text = "Gemini Vision Applet",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            OutlinedTextField(
                value = geminiApiKey,
                onValueChange = { geminiApiKey = it },
                label = { Text("Gemini API Key (Google AI Studio)") },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    OutlinedButton(onClick = { showApiKey = !showApiKey }) {
                        Text(if (showApiKey) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Text("Camera QA Model", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HubSettings.QA_MODEL_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = qaModel == preset,
                        onClick = { qaModel = preset },
                        label = { Text(preset) }
                    )
                }
            }

            Text("Gemini Live Model & Voice", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HubSettings.LIVE_MODEL_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = liveModel == preset,
                        onClick = { liveModel = preset },
                        label = { Text(preset) }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HubSettings.VOICE_PRESETS.forEach { voice ->
                    FilterChip(
                        selected = liveVoice == voice,
                        onClick = { liveVoice = voice },
                        label = { Text(voice) }
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = "Keep Groceries Applet",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            OutlinedTextField(
                value = keepServerUrl,
                onValueChange = { keepServerUrl = it },
                label = { Text("Keep Sync Server URL (e.g. http://192.168.1.42:8787)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = keepListTitle,
                onValueChange = { keepListTitle = it },
                label = { Text("Google Keep Note Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Maps: Only Speak When Wearing Glasses", fontWeight = FontWeight.Medium)
                    Text(
                        "Skips turn cues if Meta DAT reports glasses are off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = mapsOnlyWearing, onCheckedChange = { mapsOnlyWearing = it })
            }

            HorizontalDivider()

            Text(
                text = "Published App Updates (GitHub)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            OutlinedTextField(
                value = githubOwner,
                onValueChange = { githubOwner = it },
                label = { Text("GitHub Username / Org") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = githubToken,
                onValueChange = { githubToken = it },
                label = { Text("GitHub Token (Optional — needed for Private Repos)") },
                singleLine = true,
                visualTransformation = if (showGitHubToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    OutlinedButton(onClick = { showGitHubToken = !showGitHubToken }) {
                        Text(if (showGitHubToken) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = extraUpdateRepos,
                onValueChange = { extraUpdateRepos = it },
                label = { Text("Extra Repos to Track (comma-separated, e.g. owner/repo)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Discover Published Glasses Repos", fontWeight = FontWeight.Medium)
                    Text(
                        "Automatically detects new Meta glasses repos under your GitHub account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = autoDiscoverRepos, onCheckedChange = { autoDiscoverRepos = it })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Check for Updates on Launch", fontWeight = FontWeight.Medium)
                    Text(
                        "Checks GitHub Releases & dist/*.apk when Glasses Hub opens.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = autoCheckUpdates, onCheckedChange = { autoCheckUpdates = it })
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        onSave(
                            settings.copy(
                                wakeMode = wakeMode,
                                wakePhrase = wakePhrase,
                                autoSleepOnDoff = autoSleepOnDoff,
                                geminiApiKey = geminiApiKey,
                                qaModel = qaModel,
                                liveModel = liveModel,
                                liveVoice = liveVoice,
                                keepServerUrl = keepServerUrl,
                                keepListTitle = keepListTitle,
                                mapsOnlySpeakWhenWearing = mapsOnlyWearing,
                                githubOwner = githubOwner,
                                githubToken = githubToken,
                                autoDiscoverGitHubApps = autoDiscoverRepos,
                                autoCheckUpdatesOnLaunch = autoCheckUpdates,
                                extraUpdateRepos = extraUpdateRepos
                            )
                        )
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save")
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
