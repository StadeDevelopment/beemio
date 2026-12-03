package dev.stade.beemio.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.i18n.LocalStrings

private val ROW_RADIUS = 20.dp
private val ROW_INNER_RADIUS = 6.dp
private val ROW_PRESSED_RADIUS = 36.dp
private val ROW_MIN_HEIGHT = 68.dp
private val BADGE_SIZE = 42.dp

@Composable
fun StadeRowSurface(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = pressed && enabled && onClick != null
    val position = LocalGroupPosition.current
    val restingTop = when (position) {
        GroupPosition.Single, GroupPosition.Top -> ROW_RADIUS
        GroupPosition.Middle, GroupPosition.Bottom -> ROW_INNER_RADIUS
    }
    val restingBottom = when (position) {
        GroupPosition.Single, GroupPosition.Bottom -> ROW_RADIUS
        GroupPosition.Middle, GroupPosition.Top -> ROW_INNER_RADIUS
    }
    val cornerSpring = spring<Dp>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    val top by animateDpAsState(if (active) ROW_PRESSED_RADIUS else restingTop, cornerSpring, label = "rowTop")
    val bottom by animateDpAsState(if (active) ROW_PRESSED_RADIUS else restingBottom, cornerSpring, label = "rowBottom")
    val scale by animateFloatAsState(
        if (active) 0.97f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "rowScale"
    )
    Surface(
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale },
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
                    else Modifier
                )
                .heightIn(min = ROW_MIN_HEIGHT)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) { content() }
    }
}

@Composable
fun SettingsBadge(icon: ImageVector, tint: Color) {
    Surface(modifier = Modifier.size(BADGE_SIZE), shape = CircleShape, color = tint.copy(alpha = 0.12f)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
private fun RowText(title: String, subtitle: String?, titleColor: Color, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun NavigationSettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit
) {
    StadeRowSurface(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsBadge(icon, iconTint)
            Spacer(Modifier.width(14.dp))
            RowText(title, subtitle, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SwitchSettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true
) {
    StadeRowSurface(enabled = enabled, onClick = { onCheckedChange(!checked) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsBadge(icon, iconTint)
            Spacer(Modifier.width(14.dp))
            RowText(title, subtitle, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        }
    }
}

@Composable
fun ActionSettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null
) {
    StadeRowSurface(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsBadge(icon, iconTint)
            Spacer(Modifier.width(14.dp))
            RowText(title, subtitle, titleColor, Modifier.weight(1f))
        }
    }
}

@Composable
fun ChoiceSettingsRow(title: String, selected: Boolean, onClick: () -> Unit) {
    StadeRowSurface(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubpageTopBar(title: String, onBack: () -> Unit) {
    val strings = LocalStrings.current
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.back)
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
    )
}

@Composable
fun SettingsSpacer() {
    Spacer(Modifier.fillMaxWidth().height(32.dp))
}
