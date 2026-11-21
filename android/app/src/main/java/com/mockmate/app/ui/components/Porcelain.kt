package com.mockmate.app.ui.components

import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mockmate.app.R
import com.mockmate.app.ui.theme.LocalPorcelainColors

@Composable
internal fun Modifier.porcelain(
    radius: Dp,
    depth: Dp = 5.dp,
    inset: Boolean = false,
    blue: Boolean = false,
    edge: Color = Color.Unspecified,
    insetTint: Color = Color.Unspecified,
): Modifier {
    val palette = LocalPorcelainColors.current
    val scheme = MaterialTheme.colorScheme
    return drawWithCache {
        val corner = radius.toPx().coerceAtMost(size.minDimension / 2f)
        val spread = depth.toPx()
        val hardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val isTintedInset = inset && insetTint != Color.Unspecified
        val recessHighlight = if (isTintedInset) lerp(insetTint, palette.highlight, 0.58f) else palette.highlight
        val recessShadow = if (isTintedInset) lerp(palette.shadow, scheme.primary, 0.30f) else palette.shadow
        val surface = when {
            blue -> Brush.verticalGradient(listOf(palette.actionLight, palette.actionDark))
            isTintedInset -> Brush.verticalGradient(
                0f to lerp(insetTint, scheme.primary, 0.14f),
                0.32f to insetTint,
                1f to insetTint,
            )
            inset -> Brush.verticalGradient(
                0f to scheme.surfaceVariant,
                0.30f to scheme.background,
                1f to scheme.background,
            )
            else -> Brush.linearGradient(
                colors = listOf(palette.faceLight, palette.faceDark),
                start = Offset.Zero,
                end = Offset(size.width * 0.75f, size.height * 1.25f),
            )
        }
        val rim = when {
            blue -> Brush.linearGradient(listOf(palette.actionRim, palette.actionDark))
            inset -> Brush.verticalGradient(
                listOf(
                    if (edge == Color.Unspecified) scheme.outlineVariant else edge,
                    recessHighlight,
                ),
            )
            else -> Brush.linearGradient(
                if (edge == Color.Unspecified) listOf(palette.highlight, scheme.outlineVariant)
                else listOf(edge.compositeOver(palette.highlight), edge.compositeOver(scheme.outlineVariant)),
            )
        }
        val raisedShadows = if (!inset && spread > 0f && hardwareBlur) {
            listOf(
                shadowPaint(
                    face = palette.faceLight,
                    shadow = palette.highlight.copy(alpha = 0.84f),
                    radius = spread * 1.7f,
                    dx = -spread * 0.82f,
                    dy = -spread * 0.82f,
                ),
                shadowPaint(
                    face = palette.faceLight,
                    shadow = palette.shadow.copy(alpha = 0.48f),
                    radius = spread * 1.9f,
                    dx = spread * 0.9f,
                    dy = spread * 1.1f,
                ),
                shadowPaint(
                    face = palette.faceLight,
                    shadow = palette.shadow.copy(alpha = 0.22f),
                    radius = spread * 0.8f,
                    dx = spread * 0.28f,
                    dy = spread * 0.53f,
                ),
            )
        } else {
            emptyList()
        }
        val innerShadows = if (inset && hardwareBlur) {
            listOf(
                shadowPaint(
                    face = palette.faceLight,
                    shadow = recessHighlight.copy(alpha = 0.86f),
                    radius = 5.dp.toPx(),
                    dx = -2.dp.toPx(),
                    dy = -2.dp.toPx(),
                ),
                shadowPaint(
                    face = palette.faceLight,
                    shadow = recessShadow.copy(alpha = 0.58f),
                    radius = 6.dp.toPx(),
                    dx = 1.5.dp.toPx(),
                    dy = 2.8.dp.toPx(),
                ),
            )
        } else {
            emptyList()
        }
        val aperture = if (innerShadows.isNotEmpty()) {
            Path().apply { addRoundRect(0f, 0f, size.width, size.height, corner, corner, Path.Direction.CW) }
        } else {
            null
        }
        val surround = aperture?.let {
            // 遮罩主体在圆角区域外，裁剪后只留下落入凹槽的阴影和反光。
            val margin = 18.dp.toPx()
            Path(it).apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(-margin, -margin, size.width + margin, size.height + margin, Path.Direction.CW)
            }
        }

        onDrawBehind {
            if (size.minDimension <= 0f) return@onDrawBehind
            if (raisedShadows.isNotEmpty()) {
                drawIntoCanvas { canvas ->
                    for (paint in raisedShadows) {
                        canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, corner, corner, paint)
                    }
                }
            } else if (spread > 0f && !inset) {
                // Android 8 的硬件画布不支持形状模糊，保留窄幅渐变般的边缘层次。
                for (layer in 4 downTo 1) {
                    val blur = spread * layer / 4f
                    val shadowSize = Size(size.width + blur * 2, size.height + blur * 2)
                    val shadowCorner = CornerRadius(corner + blur)
                    drawRoundRect(
                        color = palette.highlight.copy(alpha = 0.16f),
                        topLeft = Offset(-spread * 0.6f - blur, -spread * 0.6f - blur),
                        size = shadowSize,
                        cornerRadius = shadowCorner,
                    )
                    drawRoundRect(
                        color = palette.shadow.copy(alpha = 0.09f),
                        topLeft = Offset(spread * 0.6f - blur, spread * 0.8f - blur),
                        size = shadowSize,
                        cornerRadius = shadowCorner,
                    )
                }
            }
            drawRoundRect(surface, cornerRadius = CornerRadius(corner))
            if (aperture != null && surround != null) {
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    val save = native.save()
                    native.clipPath(aperture)
                    for (paint in innerShadows) native.drawPath(surround, paint)
                    native.restoreToCount(save)
                }
            }
            val lineWidth = (if (!blue && !inset) 1.25.dp else 1.dp).toPx()
            if (size.minDimension > lineWidth) {
                drawRoundRect(
                    brush = rim,
                    topLeft = Offset(lineWidth / 2, lineWidth / 2),
                    size = Size(size.width - lineWidth, size.height - lineWidth),
                    cornerRadius = CornerRadius((corner - lineWidth / 2).coerceAtLeast(0f)),
                    style = Stroke(lineWidth),
                )
            }
        }
    }
}

private fun shadowPaint(face: Color, shadow: Color, radius: Float, dx: Float, dy: Float): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = face.toArgb()
        setShadowLayer(radius, dx, dy, shadow.toArgb())
    }

@Composable
internal fun InsetPanel(
    modifier: Modifier = Modifier,
    accent: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    Box(modifier.porcelain(12.dp, depth = 0.dp, inset = true, edge = accent)) { content() }
}

@Composable
internal fun BrandMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.mate_mark), contentDescription = null, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PorcelainTopBar(
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column {
        TopAppBar(
            title = title,
            navigationIcon = navigationIcon,
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun PorcelainChoiceChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
) {
    val colors = MaterialTheme.colorScheme
    val face = if (selected) {
        Modifier.porcelain(
            radius = 9.dp,
            inset = true,
            insetTint = colors.primaryContainer,
            edge = colors.primary.copy(alpha = 0.42f),
        )
    } else {
        Modifier.porcelain(radius = 9.dp, depth = 1.5.dp)
    }
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.heightIn(min = 38.dp).then(face),
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        },
        shape = RoundedCornerShape(9.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent,
            labelColor = colors.onSurface,
            selectedContainerColor = Color.Transparent,
            selectedLabelColor = colors.onPrimaryContainer,
        ),
        border = null,
    )
}

@Composable
internal fun PorcelainTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val colors = MaterialTheme.colorScheme
    val recess = LocalPorcelainColors.current.recess
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = recess,
            focusedContainerColor = colors.surfaceVariant,
            disabledContainerColor = colors.surfaceVariant,
            errorContainerColor = colors.errorContainer,
            unfocusedBorderColor = colors.outlineVariant,
        ),
    )
}

@Composable
internal fun PorcelainDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        shape = RoundedCornerShape(22.dp),
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        modifier = Modifier.porcelain(22.dp),
    )
}
