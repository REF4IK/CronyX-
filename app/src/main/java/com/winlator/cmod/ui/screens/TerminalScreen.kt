package com.winlator.cmod.ui.screens

import com.winlator.cmod.ui.components.GlassSurface
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassAccent
import com.winlator.cmod.ui.components.glassChevronColor
import com.winlator.cmod.ui.components.glassTitleColor

import com.winlator.cmod.ui.components.GlassFieldShape
import com.winlator.cmod.ui.components.GlassBottomNavClearance
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.xenvironment.ImageFs
import com.winlator.cmod.xenvironment.XEnvironment
import com.winlator.cmod.xenvironment.components.BionicProgramLauncherComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var outputText by remember { mutableStateOf("Initializing terminal...\n") }
    var commandInput by remember { mutableStateOf("") }
    var isExecuting by remember { mutableStateOf(false) }

    // Initialize environment objects (off the main thread)
    var xEnv by remember { mutableStateOf<XEnvironment?>(null) }
    var launcher by remember { mutableStateOf<BionicProgramLauncherComponent?>(null) }
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) {
            val imageFs = ImageFs.find(ctx)
            if (!imageFs.isValid) {
                null
            } else {
                val env = XEnvironment(ctx, imageFs)
                val contentsManager = ContentsManager(ctx)
                val l = BionicProgramLauncherComponent(contentsManager, null, null)
                env.addComponent(l)

                // Set execute permissions
                val binDir = File(imageFs.rootDir, "usr/bin")
                if (binDir.isDirectory) {
                    binDir.listFiles()?.forEach { file ->
                        FileUtils.chmod(file, 493) // 0755 octal is 493 decimal
                    }
                }
                Pair(env, l)
            }
        }
        if (result == null) {
            outputText = "Error: Invalid ImageFs.\n"
        } else {
            xEnv = result.first
            launcher = result.second
            outputText = "Terminal initialized.\nEnter command to begin.\n"
        }
    }

    val scrollState = rememberScrollState()

    // Auto-scroll output when text changes
    LaunchedEffect(outputText) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    fun executeCommand(cmd: String) {
        if (cmd.isBlank() || launcher == null) return
        if (cmd == "bash" || cmd == "dash") {
            outputText += "\n$ $cmd\nInteractive shells are unsupported.\n"
            commandInput = ""
            return
        }

        isExecuting = true
        outputText += "\n$ $cmd\n"
        val inputCmd = commandInput
        commandInput = ""

        scope.launch {
            val l = launcher ?: return@launch
            val result = withContext(Dispatchers.IO) {
                l.execShellCommand(inputCmd)
            }
            outputText += result + "\n"
            isExecuting = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Шапка в стекло-стиле: прозрачная, цвета из темы
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = glassTitleColor()
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.terminal),
                style = MaterialTheme.typography.titleMedium,
                color = glassTitleColor(),
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        }

        // Вывод терминала — стеклянная панель
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            GlassSurface(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(GlassTokens.InnerRadius),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .padding(12.dp)
                ) {
                    Text(
                        text = outputText,
                        color = Color(0xFF4AF626),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        // Поле ввода — прозрачная строка, стеклянное поле
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = commandInput,
                onValueChange = { commandInput = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.terminal_command_hint), color = glassChevronColor()) },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    color = glassTitleColor()
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    // Акцент по теме один на весь интерфейс, поэтому бордюр и
                    // каретка берутся от стеклянных токенов, а не зелёного «матрицы»
                    focusedBorderColor = glassAccent(),
                    unfocusedBorderColor = glassChevronColor(),
                    cursorColor = glassAccent()
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { executeCommand(commandInput) }),
                enabled = !isExecuting
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = { executeCommand(commandInput) },
                enabled = !isExecuting && commandInput.isNotBlank(),
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = glassAccent(),
                    disabledContentColor = glassChevronColor()
                )
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Run")
            }
        }

        // Плавающая панель лежит поверх экрана — под ней остаётся тёмный фон,
        // а поле ввода поднимается выше неё.
        Spacer(Modifier.height(GlassBottomNavClearance))
    }
}
