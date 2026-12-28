package es.zombielawng.nom.homeandi.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import es.zombielawng.nom.homeandi.data.remote.OmlxProfile
import java.util.Locale

/**
 * Phase 6.2/6.3: per-model settings sheet — iOS `ModelSettingsView` parity.
 * Tabs: Profiles / Basic / Advanced. Save PUTs to the oMLX settings
 * endpoint (via the repository, which caches locally even on failure);
 * Reset asks for confirmation then hits `.../settings/reset` with a
 * local-defaults fallback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSettingsSheet(viewModel: SettingsViewModel) {
    val state by viewModel.uiState.collectAsState()
    val model = state.configuringModel ?: return
    val form = state.settingsForm

    // iOS default tab is Basic (index 1 of Profiles/Basic/Advanced).
    var selectedTab by remember(model.id) { mutableIntStateOf(1) }
    var showResetAlert by remember(model.id) { mutableStateOf(false) }
    var showTypePicker by remember(model.id) { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { viewModel.closeModelSettings() },
        sheetState = sheetState,
        // Bounded height so the inner weighted region can scroll while the
        // header/tab-row/bottom bar stay pinned (iOS layout parity).
        modifier = Modifier.fillMaxHeight(0.92f)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName ?: model.id,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Text(
                        text = model.id,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1
                    )
                }
                IconButton(onClick = { viewModel.closeModelSettings() }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Profiles") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Basic") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Advanced") })
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Success / error banner (iOS banner parity)
                state.modelSettingsMessage?.let { msg ->
                    SettingsBanner(text = msg, isError = false)
                }
                state.modelSettingsError?.let { err ->
                    SettingsBanner(text = err, isError = true)
                }

                when (selectedTab) {
                    0 -> ProfilesTabContent(viewModel, state, form)
                    1 -> BasicTabContent(form, viewModel, onOpenTypePicker = { showTypePicker = true })
                    2 -> AdvancedTabContent(form, viewModel)
                }
            }

            // Bottom action bar (iOS bottomActionBar parity)
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { showResetAlert = true },
                    enabled = !state.isModelSettingsSaving && !state.isModelSettingsResetting,
                    modifier = Modifier.weight(1f)
                ) {
                    if (state.isModelSettingsResetting) {
                        CircularProgressIndicator(modifier = Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Reset")
                    }
                }
                Button(
                    onClick = { viewModel.saveModelSettings() },
                    enabled = !state.isModelSettingsSaving && !state.isModelSettingsResetting,
                    modifier = Modifier.weight(1f)
                ) {
                    if (state.isModelSettingsSaving) {
                        CircularProgressIndicator(modifier = Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Save")
                    }
                }
            }
        }
    }

    if (showResetAlert) {
        AlertDialog(
            onDismissRequest = { showResetAlert = false },
            title = { Text("Reset Model Settings") },
            text = { Text("Reset all settings for this model to server defaults? Locally cached overrides will be cleared.") },
            confirmButton = {
                Button(
                    onClick = {
                        showResetAlert = false
                        viewModel.resetModelSettings()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetAlert = false }) { Text("Cancel") }
            }
        )
    }

    if (showTypePicker) {
        val types = listOf("auto", "chat", "completion", "vlm", "embedding")
        AlertDialog(
            onDismissRequest = { showTypePicker = false },
            title = { Text("Model Type Override") },
            text = {
                Column {
                    types.forEach { type ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateSettingsForm { it.copy(modelTypeOverride = type) }
                                    showTypePicker = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = form.modelTypeOverride == type,
                                onClick = {
                                    viewModel.updateSettingsForm { it.copy(modelTypeOverride = type) }
                                    showTypePicker = false
                                }
                            )
                            Text(type, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTypePicker = false }) { Text("Done") }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Tab contents
// ---------------------------------------------------------------------------

@Composable
private fun BasicTabContent(
    form: ModelSettingsForm,
    viewModel: SettingsViewModel,
    onOpenTypePicker: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionLabel("BASIC SETTINGS")

        SettingsTextField(
            title = "Model Alias",
            subtitle = "Server-side alias for this model",
            value = form.modelAlias,
            placeholder = "None",
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(modelAlias = v) } }
        )

        // Model type override — AlertDialog radio picker (project pattern;
        // ExposedDropdownMenuBox is broken on Android 17, see Phase 5 notes).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenTypePicker)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Model Type Override", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Detect automatically or force a type",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Text(
                form.modelTypeOverride,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        HorizontalDivider()

        SettingsTextField(
            title = "Context Window",
            subtitle = "Override max context length (tokens)",
            value = form.contextWindowText,
            placeholder = "Model default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(contextWindowText = v) } }
        )
        SettingsTextField(
            title = "Max Tokens",
            subtitle = "Cap generation length per response",
            value = form.maxTokensText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(maxTokensText = v) } }
        )

        // Temperature slider (iOS 0.0–2.0, step 0.05)
        LabeledSlider(
            title = "Temperature",
            subtitle = "Sampling randomness (0.0 – 2.0)",
            valueText = form.temperatureText,
            sliderValue = (form.temperatureText.toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: 0.7).toFloat(),
            valueRange = 0f..2f,
            onSliderChange = { v ->
                viewModel.updateSettingsForm {
                    it.copy(temperatureText = String.format(Locale.US, "%.2f", v))
                }
            },
            onTextChange = { t -> viewModel.updateSettingsForm { it.copy(temperatureText = t) } }
        )

        // Top-P slider (iOS 0.0–1.0, step 0.05)
        LabeledSlider(
            title = "Top P",
            subtitle = "Nucleus sampling cutoff (0.0 – 1.0)",
            valueText = form.topPText,
            sliderValue = (form.topPText.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 1.0).toFloat(),
            valueRange = 0f..1f,
            onSliderChange = { v ->
                viewModel.updateSettingsForm {
                    it.copy(topPText = String.format(Locale.US, "%.2f", v))
                }
            },
            onTextChange = { t -> viewModel.updateSettingsForm { it.copy(topPText = t) } }
        )

        SettingsTextField(
            title = "Top K",
            subtitle = "Limit candidate tokens per step",
            value = form.topKText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(topKText = v) } }
        )
        SettingsTextField(
            title = "Min P",
            subtitle = "Relative minimum probability cutoff",
            value = form.minPText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(minPText = v) } }
        )
        SettingsTextField(
            title = "Repetition Penalty",
            subtitle = "Penalize repeated content",
            value = form.repetitionPenaltyText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(repetitionPenaltyText = v) } }
        )
        SettingsTextField(
            title = "Presence Penalty",
            subtitle = "Penalize topics already present",
            value = form.presencePenaltyText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(presencePenaltyText = v) } }
        )
        SettingsTextField(
            title = "TTL (Idle Unload Seconds)",
            subtitle = "Auto-unload after idle time",
            value = form.ttlSecondsText,
            placeholder = "Server default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(ttlSecondsText = v) } }
        )
    }
}

@Composable
private fun AdvancedTabContent(form: ModelSettingsForm, viewModel: SettingsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionLabel("REASONING & SPEED")

        SettingsToggle(
            title = "Enable Thinking Mode",
            subtitle = "Extract and isolate chain-of-thought tokens",
            checked = form.enableThinking,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(enableThinking = v) } }
        )
        SettingsToggle(
            title = "Thinking Token Budget",
            subtitle = "Limit reasoning step output tokens",
            checked = form.thinkingBudgetEnabled,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(thinkingBudgetEnabled = v) } }
        )
        if (form.thinkingBudgetEnabled) {
            SettingsTextField(
                title = "Budget Cap Tokens",
                subtitle = "Maximum reasoning tokens generated",
                value = form.thinkingBudgetText,
                placeholder = "4096",
                keyboardType = KeyboardType.Number,
                onValueChange = { v -> viewModel.updateSettingsForm { it.copy(thinkingBudgetText = v) } }
            )
        }

        SettingsToggle(
            title = "Lightning MTP (Speculative)",
            subtitle = "Multi-Token Prediction for faster decoding",
            checked = form.mtpEnabled,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(mtpEnabled = v) } }
        )
        if (form.mtpEnabled) {
            SettingsTextField(
                title = "MTP Adaptive Depth",
                subtitle = "Draft token depth (1 to 8)",
                value = form.mtpAdaptiveDepthText,
                placeholder = "4",
                keyboardType = KeyboardType.Number,
                onValueChange = { v -> viewModel.updateSettingsForm { it.copy(mtpAdaptiveDepthText = v) } }
            )
        }

        SettingsToggle(
            title = "TurboQuant KV Cache",
            subtitle = "Compresses Key-Value cache in RAM/SSD",
            checked = form.turboquantKvEnabled,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(turboquantKvEnabled = v) } }
        )
        if (form.turboquantKvEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("TurboQuant Bits", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                listOf(4.0 to "4.0 bit", 8.0 to "8.0 bit").forEach { (bits, label) ->
                    Button(
                        onClick = { viewModel.updateSettingsForm { it.copy(turboquantKvBits = bits) } },
                        colors = if (form.turboquantKvBits == bits) {
                            ButtonDefaults.buttonColors()
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        },
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Text(label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        SettingsToggle(
            title = "DFlash Acceleration",
            subtitle = "Draft model speculative decoding",
            checked = form.dflashEnabled,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(dflashEnabled = v) } }
        )
        SettingsToggle(
            title = "Apple Neural Engine (ANE)",
            subtitle = "Offload prompt prefill to the neural engine",
            checked = form.anePrefillEnabled,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(anePrefillEnabled = v) } }
        )

        SectionLabel("SAMPLING & LIMITS")

        SettingsToggle(
            title = "Force Sampling",
            subtitle = "Bypass greedy decoding overrides",
            checked = form.forceSampling,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(forceSampling = v) } }
        )
        SettingsTextField(
            title = "Max Tool Result Tokens",
            subtitle = "Cap on tool or web search output length",
            value = form.maxToolResultTokensText,
            placeholder = "Default",
            keyboardType = KeyboardType.Number,
            onValueChange = { v -> viewModel.updateSettingsForm { it.copy(maxToolResultTokensText = v) } }
        )

        SectionLabel("MODEL LIFECYCLE & FLAGS")

        SettingsToggle(
            title = "Pin in RAM",
            subtitle = "Keep model resident and prevent LRU unload",
            checked = form.isPinned,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(isPinned = v) } }
        )
        SettingsToggle(
            title = "Favorite Model",
            subtitle = "Mark as prioritized favorite in model lists",
            checked = form.isFavorite,
            onCheckedChange = { v -> viewModel.updateSettingsForm { it.copy(isFavorite = v) } }
        )
    }
}

@Composable
private fun ProfilesTabContent(
    viewModel: SettingsViewModel,
    state: SettingsUiState,
    form: ModelSettingsForm
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "AVAILABLE PROFILES",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.weight(1f)
            )
            if (state.isLoadingModelProfiles) {
                CircularProgressIndicator(modifier = Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = { viewModel.loadModelProfiles() }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload profiles")
                }
            }
        }

        if (state.modelProfiles.isEmpty() && !state.isLoadingModelProfiles) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("No Server Profiles Discovered", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Profiles allow saving named parameter presets in oMLX that can be applied to this model.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        } else {
            state.modelProfiles.forEach { profile ->
                ProfileCard(viewModel, profile, isActive = form.activeProfileName == profile.name)
            }
        }
    }
}

@Composable
private fun ProfileCard(viewModel: SettingsViewModel, profile: OmlxProfile, isActive: Boolean) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        profile.displayName ?: profile.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        profile.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (isActive) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.width(14.dp).height(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                "ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Summary chips (iOS BadgeView parity: Temp / Context / MaxTok / MTP)
            val s = profile.settings
            if (s != null) {
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    s.temperature?.let { SummaryChip("Temp", String.format(Locale.US, "%.2f", it)) }
                    s.maxContextWindow?.let { SummaryChip("Context", it.toString()) }
                    s.maxTokens?.let { SummaryChip("MaxTok", it.toString()) }
                    if (s.mtpEnabled == true) SummaryChip("MTP", "ON")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = { viewModel.applyModelProfile(profile) },
                enabled = true,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apply Profile to Model", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun SummaryChip(label: String, value: String) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            "$label: $value",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// Small building blocks
// ---------------------------------------------------------------------------

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.outline
    )
}

@Composable
private fun SettingsBanner(text: String, isError: Boolean) {
    Surface(
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(10.dp)
        )
    }
}

@Composable
private fun SettingsTextField(
    title: String,
    subtitle: String?,
    value: String,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    onValueChange: (String) -> Unit
) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder, style = MaterialTheme.typography.labelMedium) },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboardType),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun LabeledSlider(
    title: String,
    subtitle: String,
    valueText: String,
    sliderValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onSliderChange: (Float) -> Unit,
    onTextChange: (String) -> Unit
) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(
            subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = sliderValue,
                onValueChange = onSliderChange,
                valueRange = valueRange,
                // 0.05 increments (iOS step 0.05), derived from the range.
                steps = ((valueRange.endInclusive - valueRange.start) / 0.05f).toInt() - 1,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedTextField(
                value = valueText,
                onValueChange = onTextChange,
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(84.dp)
            )
        }
    }
}

@Composable
private fun SettingsToggle(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}