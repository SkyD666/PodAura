package com.skyd.podaura.ui.component

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.VisualTransformation
import com.skyd.compone.component.ComponeTextFieldStyle
import com.skyd.compone.component.DefaultTrailingIcon
import com.skyd.podaura.model.preference.appearance.TextFieldStylePreference

// Workaround for material3 1.13.0 where OutlinedTextFieldDefaults.tonalColors() still fills
// containers with OnPrimary instead of transparent (fixed upstream in I79be4).
@Composable
internal fun expressiveOutlinedTextFieldColors(): TextFieldColors =
    OutlinedTextFieldDefaults.tonalColors().copy(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
    )

@Composable
fun ComponeTextField(
    modifier: Modifier = Modifier,
    value: String,
    label: String = "",
    enabled: Boolean = true,
    readOnly: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    singleLine: Boolean = maxLines == 1,
    style: ComponeTextFieldStyle = ComponeTextFieldStyle.toEnum(TextFieldStylePreference.current),
    autoRequestFocus: Boolean = true,
    onValueChange: (String) -> Unit,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    isPassword: Boolean = false,
    placeholder: String = "",
    trailingIcon: @Composable (() -> Unit)? = DefaultTrailingIcon,
    errorMessage: String = "",
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions(),
    colors: TextFieldColors? = null,
) {
    if (colors == null) {
        com.skyd.compone.component.ComponeTextField(
            modifier = modifier,
            value = value,
            label = label,
            enabled = enabled,
            readOnly = readOnly,
            maxLines = maxLines,
            singleLine = singleLine,
            style = style,
            autoRequestFocus = autoRequestFocus,
            onValueChange = onValueChange,
            visualTransformation = visualTransformation,
            isPassword = isPassword,
            placeholder = placeholder,
            trailingIcon = trailingIcon,
            errorMessage = errorMessage,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
        )
    } else {
        com.skyd.compone.component.ComponeTextField(
            modifier = modifier,
            value = value,
            label = label,
            enabled = enabled,
            readOnly = readOnly,
            maxLines = maxLines,
            singleLine = singleLine,
            style = style,
            autoRequestFocus = autoRequestFocus,
            onValueChange = onValueChange,
            visualTransformation = visualTransformation,
            isPassword = isPassword,
            placeholder = placeholder,
            trailingIcon = trailingIcon,
            errorMessage = errorMessage,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = colors,
        )
    }
}
