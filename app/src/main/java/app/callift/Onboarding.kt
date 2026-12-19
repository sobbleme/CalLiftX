package app.callift

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val STEPS = 4

/** Native first-run flow. Collects a few basics, then hands them to [onDone]. */
@Composable
fun Onboarding(onDone: (Profile) -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf("kg") }
    var sex by rememberSaveable { mutableStateOf("m") }
    var age by rememberSaveable { mutableStateOf("") }
    var height by rememberSaveable { mutableStateOf("") }
    var weight by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf("maintain") }
    var freq by rememberSaveable { mutableStateOf("4") }

    BackHandler(enabled = step > 0) { step-- }

    val ageN = age.toIntOrNull()
    val heightN = height.replace(',', '.').toDoubleOrNull()
    val weightN = weight.replace(',', '.').toDoubleOrNull()
    val freqN = freq.toIntOrNull()
    val canGo = when (step) {
        2 -> ageN != null && ageN in 13..100 && heightN != null && heightN > 50 && weightN != null && weightN > 20
        3 -> freqN != null && freqN in 0..7
        else -> true
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Cartoon.Paper)
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        StepDots(step)
        Spacer(Modifier.height(24.dp))
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (step) {
                0 -> {
                    CartoonBox(Modifier.size(96.dp), fill = Cartoon.Yellow) {
                        Text("💪", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.align(Alignment.Center))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Welcome to CalLift X", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Track lifts, food and recovery in one place. A few quick questions and you're in.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                1 -> {
                    Text("What should we call you?", style = MaterialTheme.typography.headlineSmall)
                    CartoonField(name, { name = it.take(40) }, "Your name (optional)")
                    Text("Weight unit", style = MaterialTheme.typography.labelLarge)
                    Choice(listOf("kg" to "kg", "lb" to "lb"), unit) { unit = it }
                }
                2 -> {
                    Text("About you", style = MaterialTheme.typography.headlineSmall)
                    Text("Used to estimate your calorie and protein targets.", style = MaterialTheme.typography.bodyLarge)
                    Choice(listOf("m" to "Male", "f" to "Female"), sex) { sex = it }
                    CartoonField(age, { age = it.filter(Char::isDigit).take(3) }, "Age", KeyboardType.Number)
                    CartoonField(height, { height = it.take(6) }, "Height (cm)", KeyboardType.Decimal)
                    CartoonField(weight, { weight = it.take(6) }, "Weight ($unit)", KeyboardType.Decimal)
                }
                else -> {
                    Text("Your goal", style = MaterialTheme.typography.headlineSmall)
                    Choice(
                        listOf("bulk" to "Build muscle", "cut" to "Lose fat", "recomp" to "Recomp", "maintain" to "Maintain"),
                        goal,
                        columns = 2,
                    ) { goal = it }
                    CartoonField(freq, { freq = it.filter(Char::isDigit).take(1) }, "Training days per week", KeyboardType.Number)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            if (step > 0) {
                CartoonButton("Back", { step-- }, fill = Cartoon.White, modifier = Modifier.weight(1f))
            }
            CartoonButton(
                text = if (step == STEPS - 1) "Let's go" else "Next",
                enabled = canGo,
                fill = if (step == STEPS - 1) Cartoon.Mint else Cartoon.Orange,
                modifier = Modifier.weight(2f),
                onClick = {
                    if (step < STEPS - 1) step++ else {
                        val kg = weightN!!.let { if (unit == "lb") it / 2.2046 else it }
                        onDone(
                            Profile(
                                name = name.trim(),
                                unit = unit,
                                age = ageN!!,
                                sex = sex,
                                heightCm = heightN!!,
                                weightKg = (kg * 10).roundToInt() / 10.0,
                                goal = goal,
                                freq = freqN!!,
                            )
                        )
                    }
                },
            )
        }
        Spacer(Modifier.height(Cartoon.Shadow))
    }
}

@Composable
private fun StepDots(step: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(STEPS) { i ->
            Box(
                Modifier
                    .size(width = if (i == step) 28.dp else 12.dp, height = 12.dp)
                    .clip(CircleShape)
                    .background(if (i <= step) Cartoon.Orange else Color.Transparent)
                    .border(2.dp, Cartoon.Ink, CircleShape)
            )
        }
    }
}

@Composable
private fun CartoonField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        CartoonBox(Modifier.fillMaxWidth()) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Cartoon.Ink),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    }
}

@Composable
private fun Choice(
    options: List<Pair<String, String>>,
    selected: String,
    columns: Int = options.size,
    onPick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        options.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { (key, label) ->
                    CartoonButton(
                        text = label,
                        onClick = { onPick(key) },
                        fill = if (key == selected) Cartoon.Yellow else Cartoon.White,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
