package app.callift

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Cartoon palette: flat fills, ink outlines, hard shadows. No gradients, no glows. */
object Cartoon {
    val Ink = Color(0xFF1C1B22)
    val Paper = Color(0xFFFFF6E5)
    val Orange = Color(0xFFFF8A3D)
    val Yellow = Color(0xFFFFD23F)
    val Mint = Color(0xFF5EE6B0)
    val White = Color(0xFFFFFFFF)
    val Outline: Dp = 3.dp
    val Shadow: Dp = 4.dp
    val Shape = RoundedCornerShape(16.dp)
}

private val CartoonColors = lightColorScheme(
    primary = Cartoon.Orange,
    onPrimary = Cartoon.Ink,
    secondary = Cartoon.Yellow,
    onSecondary = Cartoon.Ink,
    tertiary = Cartoon.Mint,
    onTertiary = Cartoon.Ink,
    background = Cartoon.Paper,
    onBackground = Cartoon.Ink,
    surface = Cartoon.White,
    onSurface = Cartoon.Ink,
    outline = Cartoon.Ink,
)

private val CartoonType = Typography(
    headlineLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 32.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 28.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 24.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 17.sp),
)

@Composable
fun CalLiftTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CartoonColors, typography = CartoonType, content = content)
}

/** A flat box with a 3dp ink outline and a hard offset shadow. */
@Composable
fun CartoonBox(
    modifier: Modifier = Modifier,
    fill: Color = Cartoon.White,
    pressed: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val shift = if (pressed) Cartoon.Shadow else 0.dp
    Box(modifier, propagateMinConstraints = true) {
        Box(
            Modifier
                .matchParentSize()
                .offset(Cartoon.Shadow, Cartoon.Shadow)
                .background(Cartoon.Ink, Cartoon.Shape)
        )
        Box(
            Modifier
                .offset(shift, shift)
                .clip(Cartoon.Shape)
                .background(fill)
                .border(Cartoon.Outline, Cartoon.Ink, Cartoon.Shape),
            content = content,
        )
    }
}

@Composable
fun CartoonButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Color = Cartoon.Orange,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    CartoonBox(
        modifier = modifier.clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        ),
        fill = if (enabled) fill else Color(0xFFE4DED2),
        pressed = pressed && enabled,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = Cartoon.Ink,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}
