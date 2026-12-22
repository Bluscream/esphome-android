package io.esphome.app.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString

/**
 * A password/key field with an eye to show it. While hidden, accessibility sees only dots: Compose's secure
 * field marks itself as a password but still hands the real text to accessibility services (any app with
 * accessibility access, autofill helpers, UI dumps), so its editable text is replaced here.
 */
@Composable
fun SecretField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    var show by remember { mutableStateOf(false) }
    val masked = if (show) modifier else modifier.semantics { editableText = AnnotatedString(MASK.repeat(state.text.length)) }
    OutlinedSecureTextField(
        state,
        masked,
        label = { Text(label) },
        keyboardOptions = keyboardOptions,
        textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (show) "Hide $label" else "Show $label")
            }
        },
    )
}

private const val MASK = "•"
