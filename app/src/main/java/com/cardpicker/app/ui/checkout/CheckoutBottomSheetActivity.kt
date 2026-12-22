package com.cardpicker.app.ui.checkout

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardpicker.app.data.local.WalletTriggerMode
import com.cardpicker.app.location.PlaceCandidate
import com.cardpicker.app.service.WalletMonitorAccessibilityService
import com.cardpicker.app.ui.theme.CardPickerTheme

class CheckoutBottomSheetActivity : ComponentActivity() {

    private val viewModel: CheckoutViewModel by viewModels()
    private var latestResult: CheckoutUiState.Result? = null
    private var fromWallet: Boolean = false
    private var triggerMode: WalletTriggerMode = WalletTriggerMode.OVERLAY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
        fromWallet = intent.getBooleanExtra(EXTRA_FROM_WALLET, false)
        viewModel.triggerSource = if (fromWallet) "Google Wallet" else "App / Tile"
        triggerMode = runCatching {
            WalletTriggerMode.valueOf(
                intent.getStringExtra(EXTRA_TRIGGER_MODE) ?: WalletTriggerMode.OVERLAY.name
            )
        }.getOrDefault(WalletTriggerMode.OVERLAY)

        val headlessNotifyOnly = fromWallet && triggerMode == WalletTriggerMode.NOTIFICATION
        if (headlessNotifyOnly) {
            // Prevent window dim and animation flicker while computing in Notification-only mode.
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setWindowAnimations(0)
        }

        setContent {
            CardPickerTheme {
                val uiState by viewModel.uiState.collectAsState()
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { grants ->
                    if (grants.values.any { it }) {
                        viewModel.startCheckoutFlow()
                    }
                }

                LaunchedEffect(uiState) {
                    if (uiState is CheckoutUiState.Result) {
                        latestResult = uiState as CheckoutUiState.Result
                        if (headlessNotifyOnly) {
                            finish()
                            @Suppress("DEPRECATION")
                            overridePendingTransition(0, 0)
                        }
                    } else if (headlessNotifyOnly &&
                        (uiState is CheckoutUiState.PickingStore ||
                            uiState is CheckoutUiState.EmptyStores ||
                            uiState is CheckoutUiState.Error)
                    ) {
                        // Restore dim when user interaction is actually needed.
                        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    }
                }

                if (!headlessNotifyOnly ||
                    uiState is CheckoutUiState.PickingStore ||
                    uiState is CheckoutUiState.EmptyStores ||
                    uiState is CheckoutUiState.Error
                ) {
                    CheckoutOverlayScreen(
                        uiState = uiState,
                        onDismiss = { finish() },
                        onRetry = { viewModel.startCheckoutFlow() },
                        onSearchWider = { viewModel.searchWider() },
                        onSwitchStore = { viewModel.showNearbyStores() },
                        onGrantLocation = {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onSelectMerchant = { viewModel.onMerchantSelected(it) }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val result = latestResult
        if (fromWallet &&
            result != null &&
            (triggerMode == WalletTriggerMode.NOTIFICATION || triggerMode == WalletTriggerMode.BOTH)
        ) {
            WalletMonitorAccessibilityService.postRecommendationNotification(
                context = applicationContext,
                merchantName = result.merchantName,
                cardName = result.recommendation.cardName,
                reason = result.recommendation.reason
            )
        }
    }

    companion object {
        const val EXTRA_FROM_WALLET = "extra_from_wallet"
        const val EXTRA_TRIGGER_MODE = "extra_trigger_mode"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CheckoutOverlayScreen(
    uiState: CheckoutUiState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSearchWider: () -> Unit,
    onSwitchStore: () -> Unit,
    onGrantLocation: () -> Unit,
    onSelectMerchant: (PlaceCandidate) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when (uiState) {
                is CheckoutUiState.Locating -> {
                    LoadingStateContent(
                        title = "Finding nearby store...",
                        subtitle = "Using your current location"
                    )
                }
                is CheckoutUiState.PickingStore -> {
                    StorePickerContent(
                        state = uiState,
                        onSelectMerchant = onSelectMerchant,
                        onSearchWider = onSearchWider
                    )
                }
                is CheckoutUiState.EmptyStores -> {
                    EmptyStoresContent(
                        searchedWider = uiState.searchedWider,
                        onSearchWider = onSearchWider,
                        onRetry = onRetry
                    )
                }
                is CheckoutUiState.Computing -> {
                    LoadingStateContent(
                        title = uiState.statusText,
                        subtitle = "Checking rewards for ${uiState.merchantName}"
                    )
                }
                is CheckoutUiState.Result -> {
                    RecommendationResultContent(
                        state = uiState,
                        onSwitchStore = onSwitchStore
                    )
                }
                is CheckoutUiState.Error -> {
                    ErrorContent(
                        state = uiState,
                        onRetry = onRetry,
                        onGrantLocation = onGrantLocation
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LoadingStateContent(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CircularProgressIndicator()
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StorePickerContent(
    state: CheckoutUiState.PickingStore,
    onSelectMerchant: (PlaceCandidate) -> Unit,
    onSearchWider: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Storefront,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Where are you checking out?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
        ) {
            items(state.candidates, key = { it.id.ifBlank { it.name } }) { place ->
                ListItem(
                    headlineContent = {
                        Text(
                            text = place.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium
                        )
                    },
                    supportingContent = {
                        val typeLabel = (place.primaryType ?: place.types.firstOrNull() ?: "store")
                            .replace('_', ' ')
                            .replaceFirstChar { it.uppercase() }
                        Text("$typeLabel • ${place.distanceMeters}m")
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectMerchant(place) }
                )
                HorizontalDivider()
            }
        }
        if (state.canSearchWider) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = onSearchWider,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text("Don't see your store? Search wider (150m)")
            }
        }
    }
}

@Composable
private fun EmptyStoresContent(
    searchedWider: Boolean,
    onSearchWider: () -> Unit,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = Icons.Default.LocationSearching,
            contentDescription = null,
            modifier = Modifier.size(36.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = if (searchedWider) "No stores found within 150m" else "No stores found nearby",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Text(
            text = "Make sure GPS is accurate or move closer to the checkout counter and try again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        if (!searchedWider) {
            Button(
                onClick = onSearchWider,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Search Wider (150m)")
            }
        }
        OutlinedButton(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Try Again")
        }
    }
}

@Composable
private fun RecommendationResultContent(
    state: CheckoutUiState.Result,
    onSwitchStore: () -> Unit
) {
    val rec = state.recommendation

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Storefront,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = state.merchantName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state.hasOtherNearbyStores) {
                TextButton(onClick = onSwitchStore) {
                    Text("Change store")
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ),
            shape = RoundedCornerShape(24.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CreditCard,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = rec.cardName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }

                Text(
                    text = rec.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun ErrorContent(
    state: CheckoutUiState.Error,
    onRetry: () -> Unit,
    onGrantLocation: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        if (state.needsLocationPermission) {
            Button(
                onClick = onGrantLocation,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Grant Location Permission")
            }
        } else {
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Try Again")
            }
        }
    }
}
