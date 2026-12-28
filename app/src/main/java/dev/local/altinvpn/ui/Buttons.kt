package dev.local.altinvpn.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/*
 * Every button of the app, so that they all share one shape: Material's own default is a pill
 * and cannot be changed through the theme.
 */

/** The minimum touch size: anything smaller gets invisible margins and looks misaligned. */
private val ButtonHeight = 48.dp

private val buttonShape @Composable get() = MaterialTheme.shapes.large

@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = Button(onClick, modifier.heightIn(min = ButtonHeight), enabled, buttonShape, contentPadding = contentPadding, content = content)

@Composable
fun SoftButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = FilledTonalButton(onClick, modifier.heightIn(min = ButtonHeight), enabled, buttonShape, contentPadding = contentPadding, content = content)

@Composable
fun SoftIconButton(icon: Int, description: String, onClick: () -> Unit) =
    FilledTonalIconButton(onClick, Modifier.size(ButtonHeight), shape = buttonShape) { Icon(painterResource(icon), description) }

@Composable
fun PlainButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = TextButton(onClick, modifier, enabled, buttonShape, content = content)
