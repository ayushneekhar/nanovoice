package com.nanovoice.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanovoice.app.R
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.keyboard.dict.PersonalWordStat
import com.nanovoice.app.keyboard.snippets.SnippetEngine
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import com.nanovoice.app.ui.theme.NanoColors
import kotlin.math.roundToInt

@Composable
internal fun TypingSettingsScreen(
    settings: AppSettings,
    learnedWordCount: Int,
    snippetCount: Int,
    hasPhotosPermission: Boolean,
    hasSmsPermission: Boolean,
    isNotificationListenerEnabled: Boolean,
    isNotificationAccessGranted: Boolean,
    isBankingModePaused: Boolean,
    sandboxText: String,
    onSandboxTextChange: (String) -> Unit,
    onClearSandbox: () -> Unit,
    onBack: () -> Unit,
    onToggleAutocorrect: (Boolean) -> Unit,
    onTogglePredictions: (Boolean) -> Unit,
    onToggleHinglish: (Boolean) -> Unit,
    onToggleSwipe: (Boolean) -> Unit,
    onToggleAdaptiveTouch: (Boolean) -> Unit,
    onResetTouchCalibration: () -> Unit,
    onToggleInlineMath: (Boolean) -> Unit,
    onToggleAutoCap: (Boolean) -> Unit,
    onToggleAutoSpacePunctuation: (Boolean) -> Unit,
    onToggleDoubleSpace: (Boolean) -> Unit,
    onToggleScreenshotToClipboard: (Boolean) -> Unit,
    onToggleSmsOtpAutoDetect: (Boolean) -> Unit,
    onToggleNotificationOtpListener: (Boolean) -> Unit,
    onToggleBankingMode: (Boolean) -> Unit,
    onResumeKeyboard: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onAddSwitchKeyboardTile: () -> Unit,
    onAddBankingModeTile: () -> Unit,
    onRequestPhotosPermission: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenAppInfoSettings: () -> Unit,
    onOpenLearnedWords: () -> Unit,
    onOpenSnippets: () -> Unit
) {
    NanoSubScreenScaffold(
        title = NanoRoute.Typing.title,
        onBack = onBack,
        bottomBar = {
            DockedTryKeyboardBar(
                text = sandboxText,
                onTextChange = onSandboxTextChange,
                onClear = onClearSandbox
            )
        }
    ) {
        Column {
            SectionHeader("Correction & predictions")
            NanoSectionCard {
                ToggleRow(
                    title = "Autocorrect",
                    subtitle = "Fix typos on space; backspace undoes",
                    checked = settings.autocorrectEnabled,
                    onCheckedChange = onToggleAutocorrect
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Word predictions",
                    subtitle = "Suggest next words above keyboard",
                    checked = settings.predictionsEnabled,
                    onCheckedChange = onTogglePredictions
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Hinglish",
                    subtitle = "Hindi in Latin script alongside English",
                    checked = settings.hinglishEnabled,
                    onCheckedChange = onToggleHinglish
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Swipe typing",
                    subtitle = "Glide across letters to type",
                    checked = settings.swipeToTypeEnabled,
                    onCheckedChange = onToggleSwipe
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Adaptive Thumb Calibration",
                    subtitle = "Shift key hitboxes to where your thumb actually lands and keep learning as you type",
                    checked = settings.adaptiveTouchCalibration,
                    onCheckedChange = onToggleAdaptiveTouch
                )
                NanoInsetDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Reset Calibration",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Text(
                            text = "Forget learned offsets and return to the baseline from your typing data",
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    OutlinedButton(
                        onClick = onResetTouchCalibration,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Reset", fontSize = 12.sp, color = NanoColors.Accent)
                    }
                }
            }
        }

        Column {
            SectionHeader("Auto-formatting")
            NanoSectionCard {
                ToggleRow(
                    title = "Auto-capitalization",
                    subtitle = "Capitalize start of each sentence",
                    checked = settings.autoCapitalization,
                    onCheckedChange = onToggleAutoCap
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Space after punctuation",
                    subtitle = "Skips URLs and emails",
                    checked = settings.autoSpaceAfterPunctuation,
                    onCheckedChange = onToggleAutoSpacePunctuation
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Double-space period",
                    subtitle = "Double-tap spacebar for period",
                    checked = settings.doubleSpacePeriod,
                    onCheckedChange = onToggleDoubleSpace
                )
            }
        }

        Column {
            SectionHeader("Clipboard & OTP")
            NanoSectionCard {
                ToggleRow(
                    title = "Auto-detect SMS OTP",
                    subtitle = "Show 1-tap OTP pill when verification SMS arrives",
                    checked = settings.smsOtpAutoDetect,
                    onCheckedChange = onToggleSmsOtpAutoDetect
                )
                AnimatedVisibility(
                    visible = settings.smsOtpAutoDetect && !hasSmsPermission,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        NanoInsetDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onRequestSmsPermission() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "SMS access required",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = NanoColors.TextPrimary
                                )
                                Text(
                                    text = "Android 15+: tap App info → ⋮ → Allow restricted settings, then allow SMS",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = onOpenAppInfoSettings,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, NanoColors.Border),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("App info", fontSize = 12.sp, color = NanoColors.TextSecondary)
                                }
                                OutlinedButton(
                                    onClick = onRequestSmsPermission,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("Grant", fontSize = 12.sp, color = NanoColors.Accent)
                                }
                            }
                        }
                    }
                }
                NanoInsetDivider()
                ToggleRow(
                    title = "Screenshot to clipboard",
                    subtitle = "Add new screenshots for quick paste",
                    checked = settings.screenshotToClipboard,
                    onCheckedChange = onToggleScreenshotToClipboard
                )
                AnimatedVisibility(
                    visible = settings.screenshotToClipboard && !hasPhotosPermission,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        NanoInsetDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onRequestPhotosPermission() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Photos access required",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = NanoColors.TextPrimary
                                )
                                Text(
                                    text = "Allow access to detect new screenshots",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            OutlinedButton(
                                onClick = onRequestPhotosPermission,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Grant", fontSize = 12.sp, color = NanoColors.Accent)
                            }
                        }
                    }
                }
            }
        }

        Column {
            SectionHeader("Snippets & quick math")
            NanoSectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSnippets() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Text snippets",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$snippetCount shortcuts · Prefix triggers like ;em, ;upi, {date}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = NanoColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                        color = NanoColors.Accent
                    )
                }
                NanoInsetDivider()
                ToggleRow(
                    title = "Inline quick math",
                    subtitle = "Type =2450*1.18 or 1850/3= for a 1-tap answer chip",
                    checked = settings.inlineMathEnabled,
                    onCheckedChange = onToggleInlineMath
                )
            }
        }

        Column {
            SectionHeader("Personal dictionary")
            NanoSectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLearnedWords() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Learned words",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$learnedWordCount saved · View, add, or remove",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = NanoColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                        color = NanoColors.Accent
                    )
                }
            }
        }

        Column {
            SectionHeader("Banking App Compatibility")
            NanoSectionCard {
                AnimatedVisibility(
                    visible = isBankingModePaused,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(NanoColors.AccentSoft)
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "NanoVoice keyboard is paused",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = NanoColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Re-enable NanoVoice and tick it back on in system keyboard settings when done.",
                                style = MaterialTheme.typography.bodySmall,
                                color = NanoColors.TextSecondary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = onResumeKeyboard,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NanoColors.Accent,
                                    contentColor = Color.Black
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "Resume NanoVoice Keyboard",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        NanoInsetDivider()
                    }
                }

                ToggleRow(
                    title = "Banking mode (pause keyboard)",
                    subtitle = "Temporarily removes NanoVoice from active keyboards so bank apps like HSBC open cleanly",
                    checked = isBankingModePaused,
                    onCheckedChange = onToggleBankingMode
                )

                NanoInsetDivider()

                ToggleRow(
                    title = "Notification OTP listener",
                    subtitle = "Off recommended if bank apps (like HSBC) block NanoVoice — SMS OTP still works via SMS permission.",
                    checked = isNotificationListenerEnabled,
                    onCheckedChange = onToggleNotificationOtpListener
                )

                NanoInsetDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenNotificationListenerSettings() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Notification access",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isNotificationAccessGranted) {
                                "Currently granted — tap to revoke in Android settings"
                            } else {
                                "Not granted — open system Notification Access"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isNotificationAccessGranted) NanoColors.Accent else NanoColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    OutlinedButton(
                        onClick = onOpenNotificationListenerSettings,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isNotificationAccessGranted) NanoColors.Accent.copy(alpha = 0.55f) else NanoColors.Border
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Notification Access",
                            fontSize = 12.sp,
                            color = if (isNotificationAccessGranted) NanoColors.Accent else NanoColors.TextSecondary
                        )
                    }
                }

                NanoInsetDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onShowImePicker,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Border),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Switch keyboard",
                            fontSize = 12.sp,
                            color = NanoColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenImeSettings,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Border),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Keyboard settings",
                            fontSize = 12.sp,
                            color = NanoColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                NanoInsetDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "Add to Quick Settings",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = NanoColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Pin 1-tap tiles to your notification shade to switch keyboards or pause NanoVoice anywhere",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onAddSwitchKeyboardTile,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.55f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "+ Switch keyboard",
                                fontSize = 12.sp,
                                color = NanoColors.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onAddBankingModeTile,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.55f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "+ Banking mode",
                                fontSize = 12.sp,
                                color = NanoColors.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayoutAndFeelScreen(
    settings: AppSettings,
    sandboxText: String,
    onSandboxTextChange: (String) -> Unit,
    onClearSandbox: () -> Unit,
    onBack: () -> Unit,
    onToggleNumberRow: (Boolean) -> Unit,
    onToggleKeyPreview: (Boolean) -> Unit,
    onHeightPercentChange: (Int) -> Unit,
    onWidthPercentChange: (Int) -> Unit,
    onAlignmentChange: (KeyboardAlignment) -> Unit,
    onResetKeyboardSize: () -> Unit,
    onLongPressDelayChange: (Int) -> Unit,
    onToggleHaptic: (Boolean) -> Unit,
    onSelectHapticStyle: (HapticStyle) -> Unit,
    onHapticScaleChange: (Float) -> Unit,
    onHapticDurationChange: (Int) -> Unit,
    onPreviewHaptic: () -> Unit
) {
    val sizeCustomized = NanoSettingsSummaries.isKeyboardSizeCustomized(settings)

    NanoSubScreenScaffold(
        title = NanoRoute.LayoutAndFeel.title,
        onBack = onBack,
        bottomBar = {
            DockedTryKeyboardBar(
                text = sandboxText,
                onTextChange = onSandboxTextChange,
                onClear = onClearSandbox
            )
        }
    ) {
        Column {
            SectionHeader("Keys")
            NanoSectionCard {
                ToggleRow(
                    title = "Number row",
                    subtitle = "Show 1–0 above letters",
                    checked = settings.showNumberRow,
                    onCheckedChange = onToggleNumberRow
                )
                NanoInsetDivider()
                ToggleRow(
                    title = "Key popup",
                    subtitle = "Show character preview on tap",
                    checked = settings.showKeyPreviewPopup,
                    onCheckedChange = onToggleKeyPreview
                )
            }
        }

        Column {
            SectionHeader(
                text = "Size & timing",
                actionLabel = if (sizeCustomized) "Reset" else null,
                onActionClick = if (sizeCustomized) onResetKeyboardSize else null
            )
            NanoSectionCard {
                SliderRow(
                    title = "Height",
                    valueLabel = "${settings.keyboardHeightPercent}%",
                    minLabel = "${AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT}%",
                    maxLabel = "${AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT}%",
                    value = settings.keyboardHeightPercent.toFloat(),
                    range = AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT.toFloat()..AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT.toFloat(),
                    steps = 9,
                    onValueChange = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5)
                            .coerceIn(AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT, AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT)
                        onHeightPercentChange(snapped)
                    }
                )

                NanoInsetDivider()

                SliderRow(
                    title = "Width",
                    valueLabel = "${settings.keyboardWidthPercent}%",
                    minLabel = "${AppSettings.MIN_KEYBOARD_WIDTH_PERCENT}%",
                    maxLabel = "${AppSettings.MAX_KEYBOARD_WIDTH_PERCENT}%",
                    value = settings.keyboardWidthPercent.toFloat(),
                    range = AppSettings.MIN_KEYBOARD_WIDTH_PERCENT.toFloat()..AppSettings.MAX_KEYBOARD_WIDTH_PERCENT.toFloat(),
                    steps = 4,
                    onValueChange = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5)
                            .coerceIn(AppSettings.MIN_KEYBOARD_WIDTH_PERCENT, AppSettings.MAX_KEYBOARD_WIDTH_PERCENT)
                        onWidthPercentChange(snapped)
                    }
                )

                AnimatedVisibility(
                    visible = settings.keyboardWidthPercent < 100,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        NanoInsetDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Alignment",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NanoColors.TextPrimary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                KeyboardAlignment.entries.forEach { align ->
                                    val selected = settings.keyboardAlignment == align
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (selected) NanoColors.AccentSoft else NanoColors.Background,
                                        border = BorderStroke(1.dp, if (selected) NanoColors.Accent else NanoColors.Border),
                                        modifier = Modifier.clickable { onAlignmentChange(align) }
                                    ) {
                                        Text(
                                            text = align.label,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                NanoInsetDivider()

                SliderRow(
                    title = "Long-press delay",
                    valueLabel = "${settings.longPressDelayMs} ms",
                    subtitle = "Hold time for alternate keys",
                    minLabel = "${AppSettings.MIN_LONG_PRESS_MS} ms",
                    maxLabel = "${AppSettings.MAX_LONG_PRESS_MS} ms",
                    value = settings.longPressDelayMs.toFloat(),
                    range = AppSettings.MIN_LONG_PRESS_MS.toFloat()..AppSettings.MAX_LONG_PRESS_MS.toFloat(),
                    steps = 17,
                    onValueChange = { raw ->
                        val snapped = ((raw / 25f).roundToInt() * 25)
                            .coerceIn(AppSettings.MIN_LONG_PRESS_MS, AppSettings.MAX_LONG_PRESS_MS)
                        onLongPressDelayChange(snapped)
                    }
                )
            }
        }

        Column {
            SectionHeader("Haptics")
            NanoSectionCard {
                ToggleRow(
                    title = "Haptic feedback",
                    subtitle = "Vibrate on key press",
                    checked = settings.hapticEnabled,
                    onCheckedChange = onToggleHaptic
                )

                AnimatedVisibility(
                    visible = settings.hapticEnabled,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        NanoInsetDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "Style",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NanoColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = NanoSettingsSummaries.hapticStyleSummary(settings.hapticStyle),
                                style = MaterialTheme.typography.bodySmall,
                                color = NanoColors.TextSecondary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HapticStyle.entries.forEach { style ->
                                    val selected = settings.hapticStyle == style
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) NanoColors.AccentSoft else NanoColors.Background,
                                        border = BorderStroke(1.dp, if (selected) NanoColors.Accent else NanoColors.Border),
                                        modifier = Modifier.clickable { onSelectHapticStyle(style) }
                                    ) {
                                        Text(
                                            text = style.label,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = settings.hapticStyle == HapticStyle.SHARP_CLICK ||
                                settings.hapticStyle == HapticStyle.CRISP_TICK,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Column {
                                NanoInsetDivider()
                                SliderRow(
                                    title = "Strength",
                                    valueLabel = "${(settings.hapticScale * 100f).roundToInt()}%",
                                    minLabel = "30%",
                                    maxLabel = "100%",
                                    value = settings.hapticScale,
                                    range = AppSettings.MIN_HAPTIC_SCALE..AppSettings.MAX_HAPTIC_SCALE,
                                    steps = 13,
                                    onValueChange = { raw ->
                                        val snapped = ((raw * 20f).roundToInt() / 20f)
                                            .coerceIn(AppSettings.MIN_HAPTIC_SCALE, AppSettings.MAX_HAPTIC_SCALE)
                                        onHapticScaleChange(snapped)
                                    },
                                    onValueChangeFinished = onPreviewHaptic
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = settings.hapticStyle == HapticStyle.ULTRA_SHORT_PULSE,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Column {
                                NanoInsetDivider()
                                SliderRow(
                                    title = "Duration",
                                    valueLabel = "${settings.hapticDurationMs} ms",
                                    minLabel = "${AppSettings.MIN_HAPTIC_DURATION_MS} ms",
                                    maxLabel = "${AppSettings.MAX_HAPTIC_DURATION_MS} ms",
                                    value = settings.hapticDurationMs.toFloat(),
                                    range = AppSettings.MIN_HAPTIC_DURATION_MS.toFloat()..AppSettings.MAX_HAPTIC_DURATION_MS.toFloat(),
                                    steps = AppSettings.MAX_HAPTIC_DURATION_MS - AppSettings.MIN_HAPTIC_DURATION_MS - 1,
                                    onValueChange = { onHapticDurationChange(it.roundToInt()) },
                                    onValueChangeFinished = onPreviewHaptic
                                )
                            }
                        }

                        NanoInsetDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPreviewHaptic() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_ui_touch_app),
                                contentDescription = null,
                                tint = NanoColors.Accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Tap to test haptics",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NanoColors.Accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LearnedWordsManagerSheet(
    words: List<Pair<String, PersonalWordStat>>,
    onDismiss: () -> Unit,
    onAddWord: (String) -> Unit,
    onDeleteWord: (String) -> Unit,
    onRequestClearAll: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var newWordInput by remember { mutableStateOf("") }

    val filtered = remember(words, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) words else words.filter { it.first.contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = NanoColors.Card,
        contentColor = NanoColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Learned words (${words.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = NanoColors.TextPrimary
                    )
                    Text(
                        text = "Protected from autocorrect",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
                if (words.isNotEmpty()) {
                    TextButton(onClick = onRequestClearAll) {
                        Text("Clear all", color = NanoColors.Danger, fontSize = 12.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newWordInput,
                    onValueChange = { newWordInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = {
                        Text("Add custom word…", color = NanoColors.TextMuted, fontSize = 13.sp)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NanoColors.Accent,
                        unfocusedBorderColor = NanoColors.Border,
                        focusedContainerColor = NanoColors.Background,
                        unfocusedContainerColor = NanoColors.Background,
                        focusedTextColor = NanoColors.TextPrimary,
                        unfocusedTextColor = NanoColors.TextPrimary,
                        cursorColor = NanoColors.Accent
                    )
                )
                Button(
                    onClick = {
                        val trimmed = newWordInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddWord(trimmed)
                            newWordInput = ""
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_ui_add),
                        contentDescription = "Add word",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search learned words…", color = NanoColors.TextMuted, fontSize = 13.sp) },
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NanoColors.Accent,
                    unfocusedBorderColor = NanoColors.Border,
                    focusedContainerColor = NanoColors.Background,
                    unfocusedContainerColor = NanoColors.Background,
                    focusedTextColor = NanoColors.TextPrimary,
                    unfocusedTextColor = NanoColors.TextPrimary,
                    cursorColor = NanoColors.Accent
                )
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (words.isEmpty()) "No learned words yet." else "No matching words.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.first }) { (word, stat) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NanoColors.Background)
                                .border(1.dp, NanoColors.Border, RoundedCornerShape(10.dp))
                                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = word,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NanoColors.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                MetricPill(text = "${stat.count}×", highlight = stat.explicitlyProtected)
                            }
                            IconButton(
                                onClick = { onDeleteWord(word) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(R.drawable.ic_close),
                                    contentDescription = "Delete $word",
                                    tint = NanoColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SnippetsManagerSheet(
    snippets: List<SnippetEntry>,
    onDismiss: () -> Unit,
    onSaveSnippet: (trigger: String, expansion: String, editingId: Long?) -> Unit,
    onDeleteSnippet: (Long) -> Unit
) {
    var triggerInput by remember { mutableStateOf("") }
    var expansionInput by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<Long?>(null) }

    val quickTriggers = remember { listOf(";em", ";upi", ";addr", ";gh") }
    val normalizedTrigger = remember(triggerInput) { SnippetEngine.normalizeTrigger(triggerInput) }
    val hasDynamicVar = remember(expansionInput) {
        expansionInput.contains("{date}", ignoreCase = true) ||
            expansionInput.contains("{time}", ignoreCase = true)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = NanoColors.Card,
        contentColor = NanoColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
        ) {
            Text(
                text = "Text snippets (${snippets.size})",
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                color = NanoColors.TextPrimary
            )
            Text(
                text = "Type a prefix shortcut for a 1-tap center suggestion chip",
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Quick trigger & dynamic variable helper pills
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickTriggers.forEach { preset ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = NanoColors.Background,
                        border = BorderStroke(1.dp, NanoColors.Border),
                        modifier = Modifier.clickable {
                            triggerInput = preset
                            editingId = snippets.firstOrNull {
                                it.trigger.equals(preset, ignoreCase = true)
                            }?.let { existing ->
                                expansionInput = existing.expansion
                                existing.id
                            }
                        }
                    ) {
                        Text(
                            text = preset,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = NanoColors.TextSecondary
                        )
                    }
                }
                listOf("{date}", "{time}").forEach { variable ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = NanoColors.AccentSoft,
                        border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.45f)),
                        modifier = Modifier.clickable {
                            expansionInput = if (expansionInput.isEmpty() || expansionInput.endsWith(" ")) {
                                expansionInput + variable
                            } else {
                                "$expansionInput $variable"
                            }
                        }
                    ) {
                        Text(
                            text = "+ $variable",
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = NanoColors.Accent
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = triggerInput,
                onValueChange = { triggerInput = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Shortcut trigger (e.g. ;em, ;upi, ;addr)", color = NanoColors.TextMuted, fontSize = 13.sp) },
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NanoColors.Accent,
                    unfocusedBorderColor = NanoColors.Border,
                    focusedContainerColor = NanoColors.Background,
                    unfocusedContainerColor = NanoColors.Background,
                    focusedTextColor = NanoColors.Accent,
                    unfocusedTextColor = NanoColors.Accent,
                    cursorColor = NanoColors.Accent
                )
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = expansionInput,
                onValueChange = { expansionInput = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 3,
                placeholder = { Text("Expanded text (supports {date} and {time})", color = NanoColors.TextMuted, fontSize = 13.sp) },
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NanoColors.Accent,
                    unfocusedBorderColor = NanoColors.Border,
                    focusedContainerColor = NanoColors.Background,
                    unfocusedContainerColor = NanoColors.Background,
                    focusedTextColor = NanoColors.TextPrimary,
                    unfocusedTextColor = NanoColors.TextPrimary,
                    cursorColor = NanoColors.Accent
                )
            )

            if (hasDynamicVar && expansionInput.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                val preview = SnippetEngine.expandTemplate(expansionInput)
                Text(
                    text = "Preview: $preview",
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.Accent,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canSave = normalizedTrigger.isNotEmpty() && expansionInput.trim().isNotEmpty()
                Button(
                    onClick = {
                        if (canSave) {
                            onSaveSnippet(normalizedTrigger, expansionInput.trim(), editingId)
                            triggerInput = ""
                            expansionInput = ""
                            editingId = null
                        }
                    },
                    enabled = canSave,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black,
                        disabledContainerColor = NanoColors.CardElevated,
                        disabledContentColor = NanoColors.TextMuted
                    ),
                    contentPadding = PaddingValues(vertical = 10.dp)
                ) {
                    Text(
                        text = if (editingId != null) "Save snippet" else "Add snippet",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
                if (editingId != null) {
                    OutlinedButton(
                        onClick = {
                            editingId = null
                            triggerInput = ""
                            expansionInput = ""
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Border),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text("Cancel", color = NanoColors.TextSecondary, fontSize = 13.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (snippets.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No snippets yet. Add one above!",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(snippets, key = { "${it.id}:${it.trigger}" }) { snippet ->
                        val isEditing = editingId != null && editingId == snippet.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isEditing) NanoColors.AccentSoft else NanoColors.Background)
                                .border(
                                    1.dp,
                                    if (isEditing) NanoColors.Accent else NanoColors.Border,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    editingId = snippet.id
                                    triggerInput = snippet.trigger
                                    expansionInput = snippet.expansion
                                }
                                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = NanoColors.AccentSoft
                                ) {
                                    Text(
                                        text = snippet.trigger,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = NanoColors.Accent
                                    )
                                }
                                Text(
                                    text = snippet.expansion,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (editingId == snippet.id) {
                                        editingId = null
                                        triggerInput = ""
                                        expansionInput = ""
                                    }
                                    onDeleteSnippet(snippet.id)
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(R.drawable.ic_close),
                                    contentDescription = "Delete ${snippet.trigger}",
                                    tint = NanoColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}
