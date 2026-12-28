package com.ray.flowmeter.familysync

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ray.flowmeter.R
import com.ray.flowmeter.ui.theme.bounceClick
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FamilySyncScreen(
    viewModel: FamilySyncViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var deviceNameInput by remember(uiState.deviceName) { mutableStateOf(uiState.deviceName) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var urlInput by remember(uiState.supabaseUrlOverride) { mutableStateOf(uiState.supabaseUrlOverride) }
    var apiKeyInput by remember(uiState.apiKeyOverride) { mutableStateOf(uiState.apiKeyOverride) }
    var secretInput by remember(uiState.familySecretOverride) { mutableStateOf(uiState.familySecretOverride) }
    var secretVisible by remember { mutableStateOf(false) }

    BackHandler {
        onBack()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.title_family_sync),
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StatusOverviewCard(
                uiState = uiState,
                onCopyDeviceId = {
                    if (uiState.deviceId.isNotBlank()) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("FlowBytes Device ID", uiState.deviceId))
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(context.getString(R.string.msg_device_id_copied))
                        }
                    }
                },
            )

            QuickSetupCard(
                uiState = uiState,
                deviceNameInput = deviceNameInput,
                onDeviceNameChange = { deviceNameInput = it.take(80) },
                onSaveDeviceName = { viewModel.saveDeviceName(deviceNameInput) },
                onToggleSync = { viewModel.setSyncEnabled(it) },
                onFixUsageAccess = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                },
                onFixBattery = {
                    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = "package:${context.packageName}".toUri()
                    }
                    try {
                        context.startActivity(directIntent)
                    } catch (_: Exception) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                },
            )

            ActionsCard(
                uiState = uiState,
                onSyncNow = { viewModel.syncNow() },
                onTestConnection = { viewModel.testConnection() },
            )

            AdvancedSettingsCard(
                expanded = advancedExpanded,
                onToggleExpanded = { advancedExpanded = !advancedExpanded },
                usingCustomOverrides = uiState.usingCustomOverrides,
                urlInput = urlInput,
                onUrlChange = { urlInput = it },
                apiKeyInput = apiKeyInput,
                onApiKeyChange = { apiKeyInput = it },
                secretInput = secretInput,
                onSecretChange = { secretInput = it },
                secretVisible = secretVisible,
                onToggleSecretVisible = { secretVisible = !secretVisible },
                onSaveOverrides = {
                    viewModel.saveServerOverrides(urlInput, apiKeyInput, secretInput)
                },
                onResetOverrides = {
                    urlInput = ""
                    apiKeyInput = ""
                    secretInput = ""
                    viewModel.resetServerOverrides()
                },
            )

            TextButton(
                onClick = {
                    viewModel.hideFromSettings()
                    onBack()
                },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VisibilityOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.btn_hide_from_settings),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StatusOverviewCard(
    uiState: FamilySyncUiState,
    onCopyDeviceId: () -> Unit,
) {
    val statusBadge = resolveStatusBadge(uiState)
    val lastSyncDisplay = remember(uiState.lastSuccessfulSyncEpochMs) {
        if (uiState.lastSuccessfulSyncEpochMs <= 0L) {
            null
        } else {
            val relative = DateUtils.getRelativeTimeSpanString(
                uiState.lastSuccessfulSyncEpochMs,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
            val exact = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(uiState.lastSuccessfulSyncEpochMs))
            relative to exact
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudSync,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.label_sync_status),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Surface(
                    color = statusBadge.containerColor,
                    contentColor = statusBadge.contentColor,
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = statusBadge.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (lastSyncDisplay != null) {
                        stringResource(R.string.label_last_synced_format, lastSyncDisplay.first)
                    } else {
                        stringResource(R.string.label_never_synced)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (lastSyncDisplay != null) {
                    Text(
                        text = "${lastSyncDisplay.second} • ${stringResource(R.string.label_days_synced_format, uiState.lastDaysSynced)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (uiState.lastSyncError.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Text(
                        text = uiState.lastSyncError,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .bounceClick(onClick = onCopyDeviceId),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_device_id),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = uiState.deviceId.ifBlank { "Generating..." },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onCopyDeviceId) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy_device_id),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private data class StatusBadgeStyle(
    val label: String,
    val containerColor: Color,
    val contentColor: Color,
)

@Composable
private fun resolveStatusBadge(uiState: FamilySyncUiState): StatusBadgeStyle {
    return when {
        !uiState.isConfigured || uiState.lastSyncStatus == FamilySyncStatus.NOT_CONFIGURED -> StatusBadgeStyle(
            label = stringResource(R.string.status_not_configured),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        !uiState.usageAccessGranted || uiState.lastSyncStatus == FamilySyncStatus.HEARTBEAT_ONLY -> StatusBadgeStyle(
            label = stringResource(R.string.status_permission_missing),
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        uiState.lastSyncStatus == FamilySyncStatus.ERROR -> StatusBadgeStyle(
            label = stringResource(R.string.status_sync_error),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        uiState.lastSyncStatus == FamilySyncStatus.SUCCESS -> StatusBadgeStyle(
            label = stringResource(R.string.status_synced),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        else -> StatusBadgeStyle(
            label = stringResource(R.string.status_ready),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun QuickSetupCard(
    uiState: FamilySyncUiState,
    deviceNameInput: String,
    onDeviceNameChange: (String) -> Unit,
    onSaveDeviceName: () -> Unit,
    onToggleSync: (Boolean) -> Unit,
    onFixUsageAccess: () -> Unit,
    onFixBattery: () -> Unit,
) {
    val sanitizedPending = FamilySyncPreferences.sanitizeDeviceName(deviceNameInput)
    val canSaveName = deviceNameInput.trim().isNotEmpty() && sanitizedPending != uiState.deviceName

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.section_quick_setup),
                style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 1.1.sp),
                color = MaterialTheme.colorScheme.primary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_enable_family_sync),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.desc_enable_family_sync),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = uiState.syncEnabled,
                    onCheckedChange = onToggleSync,
                    thumbContent = {
                        Icon(
                            imageVector = if (uiState.syncEnabled) Icons.Rounded.Check else Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = deviceNameInput,
                    onValueChange = onDeviceNameChange,
                    label = { Text(stringResource(R.string.label_device_name)) },
                    placeholder = { Text(stringResource(R.string.placeholder_device_name)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onSaveDeviceName,
                    enabled = canSaveName,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(54.dp),
                ) {
                    Text(stringResource(R.string.btn_save_config), fontWeight = FontWeight.Bold)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Text(
                text = stringResource(R.string.section_permission_health),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            PermissionChecklistRow(
                title = stringResource(R.string.label_usage_access),
                description = if (uiState.usageAccessGranted) {
                    stringResource(R.string.status_usage_access_ok)
                } else {
                    stringResource(R.string.status_usage_access_missing)
                },
                isHealthy = uiState.usageAccessGranted,
                isCritical = true,
                onFixClick = onFixUsageAccess,
            )

            PermissionChecklistRow(
                title = stringResource(R.string.label_unrestricted_battery),
                description = if (uiState.batteryUnrestricted) {
                    stringResource(R.string.status_battery_ok)
                } else {
                    stringResource(R.string.status_battery_optimized)
                },
                isHealthy = uiState.batteryUnrestricted,
                isCritical = false,
                onFixClick = onFixBattery,
            )
        }
    }
}

@Composable
private fun PermissionChecklistRow(
    title: String,
    description: String,
    isHealthy: Boolean,
    isCritical: Boolean,
    onFixClick: () -> Unit,
) {
    val tint = when {
        isHealthy -> Color(0xFF2E7D32)
        isCritical -> MaterialTheme.colorScheme.error
        else -> Color(0xFFEF6C00)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when {
                isHealthy -> Icons.Rounded.CheckCircle
                isCritical -> Icons.Rounded.Warning
                else -> Icons.Rounded.BatteryAlert
            },
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!isHealthy) {
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = onFixClick,
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(stringResource(R.string.btn_fix), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ActionsCard(
    uiState: FamilySyncUiState,
    onSyncNow: () -> Unit,
    onTestConnection: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onSyncNow,
                    enabled = !uiState.isSyncing,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    if (uiState.isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = stringResource(R.string.btn_sync_now),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                OutlinedButton(
                    onClick = onTestConnection,
                    enabled = !uiState.isTestingConnection,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    if (uiState.isTestingConnection) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.NetworkCheck,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = stringResource(R.string.btn_test_connection),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            uiState.lastConnectionTestResult?.let { result ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = if (uiState.lastConnectionTestIsError) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    },
                    contentColor = if (uiState.lastConnectionTestIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    },
                ) {
                    Text(
                        text = result,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AdvancedSettingsCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    usingCustomOverrides: Boolean,
    urlInput: String,
    onUrlChange: (String) -> Unit,
    apiKeyInput: String,
    onApiKeyChange: (String) -> Unit,
    secretInput: String,
    onSecretChange: (String) -> Unit,
    secretVisible: Boolean,
    onToggleSecretVisible: () -> Unit,
    onSaveOverrides: () -> Unit,
    onResetOverrides: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .bounceClick(onClick = onToggleExpanded)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.section_advanced_server_settings),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (usingCustomOverrides) {
                            stringResource(R.string.status_using_custom_overrides)
                        } else {
                            stringResource(R.string.status_using_buildconfig_defaults)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.desc_advanced_server_overrides),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        label = { Text(stringResource(R.string.label_supabase_url)) },
                        placeholder = { Text("https://your-project.supabase.co") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = onApiKeyChange,
                        label = { Text(stringResource(R.string.label_supabase_api_key)) },
                        placeholder = { Text("sb_publishable_...") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = secretInput,
                        onValueChange = onSecretChange,
                        label = { Text(stringResource(R.string.label_family_secret)) },
                        singleLine = true,
                        visualTransformation = if (secretVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = onToggleSecretVisible) {
                                Icon(
                                    imageVector = if (secretVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = null,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onResetOverrides) {
                            Text(stringResource(R.string.btn_reset_defaults))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onSaveOverrides,
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(stringResource(R.string.btn_save_config), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
