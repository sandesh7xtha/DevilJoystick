package dev.mobilegamepad.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.mobilegamepad.input.InputStateHolder
import dev.mobilegamepad.transport.ConnectionStatus
import dev.mobilegamepad.transport.GamepadSender
import dev.mobilegamepad.transport.TransportConfig
import dev.mobilegamepad.transport.TransportMode
import dev.mobilegamepad.transport.UdpDiscovery
import dev.mobilegamepad.transport.WifiHotspotConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DEFAULT_PC_IP = "192.168.137.1"
private enum class RightControlMode { JOYSTICK, TOUCHPAD }
private enum class InputMode { JOYSTICK, KEYBOARD_MOUSE }
private enum class ComputerInputMode { KEYBOARD, MOUSE }
private enum class ControlId(val label: String) {
    LEFT_STICK("L STICK"),
    RIGHT_STICK("R STICK"),
    DPAD("D-PAD"),
    FACE_BUTTONS("ABXY"),
    LB("LB"),
    LT("LT"),
    RB("RB"),
    RT("RT"),
    L3("L3"),
    R3("R3"),
    BACK("BACK"),
    START("START")
}
private data class ControlPosition(val x: Float, val y: Float, val scale: Float = 1f)
private data class SetupQr(val ssid: String, val password: String, val host: String)
private val DefaultControlLayout = mapOf(
    ControlId.LEFT_STICK to ControlPosition(0.36f, 0.73f),
    ControlId.RIGHT_STICK to ControlPosition(0.64f, 0.73f),
    ControlId.DPAD to ControlPosition(0.16f, 0.48f),
    ControlId.FACE_BUTTONS to ControlPosition(0.84f, 0.48f),
    ControlId.LB to ControlPosition(0.085f, 0.10f),
    ControlId.LT to ControlPosition(0.215f, 0.10f),
    ControlId.RB to ControlPosition(0.915f, 0.10f),
    ControlId.RT to ControlPosition(0.785f, 0.10f),
    ControlId.L3 to ControlPosition(0.36f, 0.32f),
    ControlId.R3 to ControlPosition(0.64f, 0.32f),
    ControlId.BACK to ControlPosition(0.45f, 0.17f),
    ControlId.START to ControlPosition(0.55f, 0.17f)
)
private val ScreenBackground = Color(0xFF10151F)
private val ControlPlate = Color(0xFF202936)
private val ControlSurface = Color(0xFF354253)
private val ControlEdge = Color(0xFF526276)
private val Accent = Color(0xFF65B5FF)

private fun loadControlLayout(preferences: android.content.SharedPreferences): Map<ControlId, ControlPosition> =
    ControlId.values().associateWith { control ->
        val default = DefaultControlLayout.getValue(control)
        val prefix = "layout_${control.name.lowercase()}"
        val x = preferences.getFloat("${prefix}_x", default.x).takeIf { it.isFinite() } ?: default.x
        val y = preferences.getFloat("${prefix}_y", default.y).takeIf { it.isFinite() } ?: default.y
        val scale = preferences.getFloat("${prefix}_scale", default.scale).takeIf { it.isFinite() }
            ?.coerceIn(0.65f, 1.7f) ?: default.scale
        ControlPosition(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), scale)
    }

private fun saveControlLayout(
    preferences: android.content.SharedPreferences,
    layout: Map<ControlId, ControlPosition>
) {
    val editor = preferences.edit()
    layout.forEach { (control, position) ->
        val prefix = "layout_${control.name.lowercase()}"
        editor.putFloat("${prefix}_x", position.x)
            .putFloat("${prefix}_y", position.y)
            .putFloat("${prefix}_scale", position.scale)
    }
    editor.apply()
}

private fun parseSetupQr(contents: String): SetupQr? {
    val uri = Uri.parse(contents)
    if (uri.scheme != "devilgamepad" || uri.host != "setup") return null
    val ssid = uri.getQueryParameter("ssid")?.takeIf { it.isNotBlank() } ?: return null
    val host = uri.getQueryParameter("host") ?: return null
    val port = uri.getQueryParameter("port")?.toIntOrNull()
    val addressParts = host.split('.')
    if (
        port != 5005 ||
        addressParts.size != 4 ||
        addressParts.any { it.toIntOrNull()?.let { octet -> octet in 0..255 } != true }
    ) {
        return null
    }
    return SetupQr(ssid, uri.getQueryParameter("password").orEmpty(), host)
}

@Composable
fun GamepadScreen(input: InputStateHolder, sender: GamepadSender) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("gamepad", Context.MODE_PRIVATE) }
    val status by sender.status.collectAsState()
    var mode by remember {
        mutableStateOf(
            runCatching { TransportMode.valueOf(preferences.getString("mode", null) ?: "") }
                .getOrDefault(TransportMode.USB_ADB_TCP)
        )
    }
    var host by remember {
        val savedHost = preferences.getString("last_ip", null)
        mutableStateOf(
            if (savedHost.isNullOrBlank() || savedHost == "192.168.43.1") DEFAULT_PC_IP
            else savedHost
        )
    }
    var rightControlMode by remember {
        mutableStateOf(
            runCatching {
                RightControlMode.valueOf(
                    preferences.getString("right_control", RightControlMode.JOYSTICK.name)
                        ?: RightControlMode.JOYSTICK.name
                )
            }.getOrDefault(RightControlMode.JOYSTICK)
        )
    }
    var inputMode by remember { mutableStateOf(InputMode.JOYSTICK) }
    var computerInputMode by remember { mutableStateOf(ComputerInputMode.KEYBOARD) }
    var layoutEditing by remember { mutableStateOf(false) }
    var controlLayout by remember { mutableStateOf(loadControlLayout(preferences)) }
    val latestControlLayout by rememberUpdatedState(controlLayout)
    var showConnection by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(false) }
    var gyroEnabled by remember { mutableStateOf(false) }
    var hapticsEnabled by remember {
        mutableStateOf(preferences.getBoolean("haptics_enabled", false))
    }
    var centerYaw by remember { mutableFloatStateOf(0f) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pendingSetup by remember { mutableStateOf<SetupQr?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val hotspotConnector = remember(context) { WifiHotspotConnector(context) }

    DisposableEffect(hotspotConnector) {
        onDispose { hotspotConnector.close() }
    }
    DisposableEffect(preferences) {
        onDispose { saveControlLayout(preferences, latestControlLayout) }
    }
    LaunchedEffect(input, hapticsEnabled) {
        input.setHapticsEnabled(hapticsEnabled)
    }

    val connectSetup: (SetupQr) -> Unit = { setup ->
        hotspotConnector.connect(
            ssid = setup.ssid,
            password = setup.password,
            onConnected = {
                mode = TransportMode.DIRECT_UDP
                host = setup.host
                preferences.edit()
                    .putString("mode", mode.name)
                    .putString("last_ip", setup.host)
                    .apply()
                sender.select(TransportConfig(TransportMode.DIRECT_UDP, setup.host))
            },
            onFailure = { message -> qrError = message }
        )
    }

    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val setup = pendingSetup
        pendingSetup = null
        if (setup != null) {
            if (granted) connectSetup(setup)
            else qrError = "Allow nearby Wi-Fi access to join the hotspot from its QR code."
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val setup = result.contents?.let(::parseSetupQr)
        if (result.contents != null && setup == null) {
            qrError = "That QR code is not a Devil Joystick connection code."
        } else if (setup != null) {
            val permission = if (Build.VERSION.SDK_INT >= 33) {
                Manifest.permission.NEARBY_WIFI_DEVICES
            } else {
                Manifest.permission.ACCESS_FINE_LOCATION
            }
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                connectSetup(setup)
            } else {
                pendingSetup = setup
                wifiPermissionLauncher.launch(permission)
            }
        }
    }

    GyroInput(enabled = gyroEnabled, input = input, onYaw = { yaw = it }, centerYaw = centerYaw)

    Column(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF192536), ScreenBackground, Color(0xFF10151F)))
        ).padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        ControllerHeader(
            status = status,
            computer = inputMode == InputMode.KEYBOARD_MOUSE,
            computerInputMode = computerInputMode,
            onMode = { computer ->
                if (layoutEditing) {
                    layoutEditing = false
                    input.setLayoutEditing(false)
                    saveControlLayout(preferences, controlLayout)
                }
                inputMode = if (computer) InputMode.KEYBOARD_MOUSE else InputMode.JOYSTICK
                input.setMouseMode(computer && computerInputMode == ComputerInputMode.MOUSE)
                input.setKeyboardMode(computer && computerInputMode == ComputerInputMode.KEYBOARD)
            },
            onComputerInputMode = { selected ->
                computerInputMode = selected
                if (inputMode == InputMode.KEYBOARD_MOUSE) {
                    input.setMouseMode(selected == ComputerInputMode.MOUSE)
                    input.setKeyboardMode(selected == ComputerInputMode.KEYBOARD)
                }
            },
            layoutEditing = layoutEditing,
            onEditLayout = {
                layoutEditing = !layoutEditing
                input.setLayoutEditing(layoutEditing)
                if (!layoutEditing) saveControlLayout(preferences, controlLayout)
            },
            onConnection = { showConnection = true },
            onScanQr = {
                val options = ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("Scan the QR code from Devil Joystick Receiver")
                    setBeepEnabled(false)
                    setOrientationLocked(false)
                }
                scanLauncher.launch(options)
            },
            onSettings = { showControls = true }
        )
        if (inputMode == InputMode.JOYSTICK) {
            ControllerDeck(
                input = input,
                rightMode = rightControlMode,
                layout = controlLayout,
                editing = layoutEditing,
                onLayoutChange = { controlLayout = it },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        } else if (computerInputMode == ComputerInputMode.MOUSE) {
            MouseControlPanel(input, Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp))
        } else {
            KeyboardControlPanel(input, Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp))
        }
    }

    if (showControls) {
        AlertDialog(
            onDismissRequest = { showControls = false },
            title = { Text("Controller settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Right stick input", color = Accent)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RightControlMode.values().forEach { option ->
                            ControlModeButton(
                                label = if (option == RightControlMode.JOYSTICK) "STICK" else "PAD",
                                selected = rightControlMode == option,
                                width = 76.dp,
                                onClick = {
                                    rightControlMode = option
                                    preferences.edit().putString("right_control", option.name).apply()
                                }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Gyro steering", modifier = Modifier.weight(1f))
                        Switch(checked = gyroEnabled, onCheckedChange = { gyroEnabled = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Button vibration", modifier = Modifier.weight(1f))
                        Switch(
                            checked = hapticsEnabled,
                            onCheckedChange = { enabled ->
                                hapticsEnabled = enabled
                                preferences.edit().putBoolean("haptics_enabled", enabled).apply()
                            }
                        )
                    }
                    TextButton(onClick = { centerYaw = yaw }, enabled = gyroEnabled) {
                        Text("Center gyro")
                    }
                    TextButton(onClick = {
                        controlLayout = DefaultControlLayout
                        saveControlLayout(preferences, controlLayout)
                    }) {
                        Text("Reset control layout")
                    }
                    TextButton(onClick = {
                        context.startActivity(Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + context.packageName)
                        ))
                    }) { Text("Battery optimization") }
                }
            },
            confirmButton = { TextButton(onClick = { showControls = false }) { Text("Done") } }
        )
    }

    if (showConnection) {
        ConnectionDialog(
            initialMode = mode,
            initialHost = host,
            onDismiss = { showConnection = false },
            onConnect = { selectedMode, selectedHost ->
                mode = selectedMode
                host = selectedHost
                preferences.edit().putString("mode", selectedMode.name).putString("last_ip", selectedHost).apply()
                sender.select(TransportConfig(selectedMode, selectedHost))
                showConnection = false
            },
            onDiscover = {
                scope.launch {
                    val discovered = withContext(Dispatchers.IO) { UdpDiscovery.discover() }
                    if (discovered != null) {
                        host = discovered
                        preferences.edit().putString("last_ip", discovered).apply()
                    }
                }
            }
        )
    }

    qrError?.let { message ->
        AlertDialog(
            onDismissRequest = { qrError = null },
            title = { Text("QR connection failed") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { qrError = null }) { Text("OK") }
            }
        )
    }
}

@Composable
private fun ControllerHeader(
    status: ConnectionStatus,
    computer: Boolean,
    computerInputMode: ComputerInputMode,
    layoutEditing: Boolean,
    onMode: (Boolean) -> Unit,
    onComputerInputMode: (ComputerInputMode) -> Unit,
    onEditLayout: () -> Unit,
    onConnection: () -> Unit,
    onScanQr: () -> Unit,
    onSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("DEVIL JOYSTICK", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Canvas(Modifier.size(7.dp)) {
                    drawCircle(if (status.connected) Color(0xFF65D9A0) else Color(0xFFFFB45E))
                }
                Text(
                    if (status.connected) "Connected · " + status.txHz + " Hz" else "Disconnected",
                    color = Color(0xFFB1C2D5),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1
                )
            }
        }
        ControlModeButton("GAME", !computer, { onMode(false) }, 54.dp)
        ControlModeButton("K+M", computer, { onMode(true) }, 48.dp)
        if (computer) {
            ControlModeButton(
                "KEYS",
                computerInputMode == ComputerInputMode.KEYBOARD,
                { onComputerInputMode(ComputerInputMode.KEYBOARD) },
                48.dp
            )
            ControlModeButton(
                "MOUSE",
                computerInputMode == ComputerInputMode.MOUSE,
                { onComputerInputMode(ComputerInputMode.MOUSE) },
                58.dp
            )
        } else {
            ControlModeButton("EDIT", layoutEditing, onEditLayout, 50.dp)
        }
        ControlModeButton("QR", false, onScanQr, 42.dp)
        ControlModeButton("LINK", false, onConnection, 52.dp)
        ControlModeButton("SET", false, onSettings, 46.dp)
    }
}

@Composable
private fun ControllerDeck(
    input: InputStateHolder,
    rightMode: RightControlMode,
    layout: Map<ControlId, ControlPosition>,
    editing: Boolean,
    onLayoutChange: (Map<ControlId, ControlPosition>) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val w = maxWidth
        val h = maxHeight
        val baseStick = minOf(w * 0.24f, h * 0.53f, 190.dp)
        val leftStick = baseStick * layout.getValue(ControlId.LEFT_STICK).scale
        val rightStick = baseStick * layout.getValue(ControlId.RIGHT_STICK).scale
        val dpad = minOf(w * 0.20f, h * 0.48f, 154.dp) * layout.getValue(ControlId.DPAD).scale
        val face = minOf(w * 0.055f, h * 0.145f, 48.dp) * layout.getValue(ControlId.FACE_BUTTONS).scale
        val faceGroup = face * 3 + 4.dp * layout.getValue(ControlId.FACE_BUTTONS).scale
        val faceWidth = face * 2 + 10.dp * layout.getValue(ControlId.FACE_BUTTONS).scale
        val baseShoulderWidth = minOf(w * 0.12f, 102.dp)
        val baseShoulderHeight = minOf(h * 0.16f, 44.dp)
        val baseSmallWidth = minOf(w * 0.085f, 68.dp)
        val baseSmallHeight = minOf(h * 0.14f, 38.dp)

        fun place(control: ControlId, width: Dp, height: Dp): Modifier {
            val position = layout.getValue(control)
            return Modifier.offset(
                x = w * position.x - width / 2,
                y = h * position.y - height / 2
            ).size(width, height)
        }

        fun moveControl(control: ControlId, dx: Float, dy: Float, width: Dp, height: Dp) {
            val old = layout.getValue(control)
            val halfWidth = with(density) { width.toPx() } / (with(density) { w.toPx() } * 2f)
            val halfHeight = with(density) { height.toPx() } / (with(density) { h.toPx() } * 2f)
            val next = old.copy(
                x = (old.x + dx).coerceIn(halfWidth, 1f - halfWidth),
                y = (old.y + dy).coerceIn(halfHeight, 1f - halfHeight)
            )
            onLayoutChange(layout + (control to next))
        }

        fun resizeControl(control: ControlId, amount: Float) {
            val old = layout.getValue(control)
            onLayoutChange(layout + (control to old.copy(scale = (old.scale + amount).coerceIn(0.65f, 1.7f))))
        }

        val parentWidthPx = with(density) { w.toPx() }
        val parentHeightPx = with(density) { h.toPx() }

        Canvas(Modifier.fillMaxSize()) {
            val edge = Color(0xFF344558)
            val line = Path().apply {
                moveTo(size.width * 0.025f, size.height * 0.82f)
                cubicTo(size.width * 0.10f, size.height * 1.02f,
                    size.width * 0.22f, size.height * 1.01f,
                    size.width * 0.29f, size.height * 0.94f)
                moveTo(size.width * 0.71f, size.height * 0.94f)
                cubicTo(size.width * 0.78f, size.height * 1.01f,
                    size.width * 0.90f, size.height * 1.02f,
                    size.width * 0.975f, size.height * 0.82f)
            }
            drawPath(line, edge, style = Stroke(1.dp.toPx()))
            drawLine(
                color = Accent.copy(alpha = 0.65f),
                start = Offset(size.width * 0.47f, size.height * 0.29f),
                end = Offset(size.width * 0.53f, size.height * 0.29f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        val lbWidth = baseShoulderWidth * layout.getValue(ControlId.LB).scale
        val lbHeight = baseShoulderHeight * layout.getValue(ControlId.LB).scale
        EditableControl(
            ControlId.LB, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.LB, lbWidth, lbHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, lbWidth, lbHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "LB", 4, lbWidth, lbHeight, modifier = Modifier.fillMaxSize()) }

        val ltWidth = baseShoulderWidth * layout.getValue(ControlId.LT).scale
        val ltHeight = baseShoulderHeight * layout.getValue(ControlId.LT).scale
        EditableControl(
            ControlId.LT, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.LT, ltWidth, ltHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, ltWidth, ltHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { TriggerButton(input, "LT", true, ltWidth, ltHeight, Modifier.fillMaxSize()) }

        val rbWidth = baseShoulderWidth * layout.getValue(ControlId.RB).scale
        val rbHeight = baseShoulderHeight * layout.getValue(ControlId.RB).scale
        EditableControl(
            ControlId.RB, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.RB, rbWidth, rbHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, rbWidth, rbHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "RB", 5, rbWidth, rbHeight, modifier = Modifier.fillMaxSize()) }

        val rtWidth = baseShoulderWidth * layout.getValue(ControlId.RT).scale
        val rtHeight = baseShoulderHeight * layout.getValue(ControlId.RT).scale
        EditableControl(
            ControlId.RT, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.RT, rtWidth, rtHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, rtWidth, rtHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { TriggerButton(input, "RT", false, rtWidth, rtHeight, Modifier.fillMaxSize()) }

        EditableControl(
            ControlId.DPAD, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.DPAD, dpad, dpad),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, dpad, dpad) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { DPad(input, dpad, Modifier.fillMaxSize()) }

        EditableControl(
            ControlId.FACE_BUTTONS, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.FACE_BUTTONS, faceWidth, faceGroup),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, faceWidth, faceGroup) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { FaceButtons(input, face, Modifier.fillMaxSize()) }

        EditableControl(
            ControlId.LEFT_STICK, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.LEFT_STICK, leftStick, leftStick),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, leftStick, leftStick) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { AnalogStick(input, true, leftStick, Modifier.fillMaxSize()) }

        if (rightMode == RightControlMode.JOYSTICK) {
            EditableControl(
                ControlId.RIGHT_STICK, editing, parentWidthPx, parentHeightPx,
                modifier = place(ControlId.RIGHT_STICK, rightStick, rightStick),
                onMove = { id, dx, dy -> moveControl(id, dx, dy, rightStick, rightStick) },
                onResize = { id, amount -> resizeControl(id, amount) }
            ) { AnalogStick(input, false, rightStick, Modifier.fillMaxSize()) }
        } else {
            val padWidth = rightStick * 1.08f
            val padHeight = rightStick * 0.76f
            EditableControl(
                ControlId.RIGHT_STICK, editing, parentWidthPx, parentHeightPx,
                modifier = place(ControlId.RIGHT_STICK, padWidth, padHeight),
                onMove = { id, dx, dy -> moveControl(id, dx, dy, padWidth, padHeight) },
                onResize = { id, amount -> resizeControl(id, amount) }
            ) { AimTouchpad(input, padWidth, padHeight, Modifier.fillMaxSize()) }
        }

        val l3Width = baseSmallWidth * layout.getValue(ControlId.L3).scale
        val l3Height = baseSmallHeight * layout.getValue(ControlId.L3).scale
        EditableControl(
            ControlId.L3, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.L3, l3Width, l3Height),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, l3Width, l3Height) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "L3", 8, l3Width, l3Height, modifier = Modifier.fillMaxSize()) }

        val r3Width = baseSmallWidth * layout.getValue(ControlId.R3).scale
        val r3Height = baseSmallHeight * layout.getValue(ControlId.R3).scale
        EditableControl(
            ControlId.R3, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.R3, r3Width, r3Height),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, r3Width, r3Height) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "R3", 9, r3Width, r3Height, modifier = Modifier.fillMaxSize()) }

        val backWidth = baseSmallWidth * layout.getValue(ControlId.BACK).scale
        val backHeight = baseSmallHeight * layout.getValue(ControlId.BACK).scale
        EditableControl(
            ControlId.BACK, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.BACK, backWidth, backHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, backWidth, backHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "BACK", 6, backWidth, backHeight, modifier = Modifier.fillMaxSize()) }

        val startWidth = baseSmallWidth * layout.getValue(ControlId.START).scale
        val startHeight = baseSmallHeight * layout.getValue(ControlId.START).scale
        EditableControl(
            ControlId.START, editing, parentWidthPx, parentHeightPx,
            modifier = place(ControlId.START, startWidth, startHeight),
            onMove = { id, dx, dy -> moveControl(id, dx, dy, startWidth, startHeight) },
            onResize = { id, amount -> resizeControl(id, amount) }
        ) { HoldButton(input, "START", 7, startWidth, startHeight, modifier = Modifier.fillMaxSize()) }

        if (editing) {
            Text(
                "EDIT LAYOUT  •  DRAG TO MOVE  •  DRAG CORNER TO RESIZE",
                color = Accent,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun EditableControl(
    control: ControlId,
    editing: Boolean,
    parentWidthPx: Float,
    parentHeightPx: Float,
    modifier: Modifier,
    onMove: (ControlId, Float, Float) -> Unit,
    onResize: (ControlId, Float) -> Unit,
    content: @Composable () -> Unit
) {
    val latestOnMove by rememberUpdatedState(onMove)
    val latestOnResize by rememberUpdatedState(onResize)
    Box(modifier) {
        content()
        if (editing) {
            Box(
                Modifier.matchParentSize().pointerInput(control, parentWidthPx, parentHeightPx) {
                    val controlWidthPx = size.width.toFloat()
                    val controlHeightPx = size.height.toFloat()
                    val handleSize = 34.dp.toPx()
                    var resizing = false
                    detectDragGestures(
                        onDragStart = { start ->
                            resizing = start.x >= controlWidthPx - handleSize &&
                                start.y >= controlHeightPx - handleSize
                        }
                    ) { change, dragAmount ->
                        if (resizing) {
                            val amount = (dragAmount.x / controlWidthPx + dragAmount.y / controlHeightPx) * 0.5f
                            latestOnResize(control, amount)
                        } else {
                            latestOnMove(
                                control,
                                dragAmount.x / parentWidthPx,
                                dragAmount.y / parentHeightPx
                            )
                        }
                        change.consume()
                    }
                }
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawRoundRect(
                        color = Accent,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
                        style = Stroke(2.dp.toPx())
                    )
                    val handle = 20.dp.toPx()
                    drawRoundRect(
                        color = Accent,
                        topLeft = Offset(size.width - handle, size.height - handle),
                        size = Size(handle, handle),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                    )
                }
                Text(
                    control.label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopCenter)
                        .background(Color(0xCC182230), RoundedCornerShape(bottomStart = 5.dp, bottomEnd = 5.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
    }
}

@Composable
private fun ConnectionDialog(
    initialMode: TransportMode,
    initialHost: String,
    onDismiss: () -> Unit,
    onConnect: (TransportMode, String) -> Unit,
    onDiscover: () -> Unit
) {
    var mode by remember { mutableStateOf(initialMode) }
    var host by remember { mutableStateOf(initialHost) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connection") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TransportMode.values().forEach { option ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == option, onClick = { mode = option })
                        Text(option.label)
                    }
                }
                if (mode != TransportMode.USB_ADB_TCP) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("PC IP address") },
                        singleLine = true
                    )
                    TextButton(onClick = onDiscover) { Text("Discover PC on LAN") }
                } else {
                    Text("Connect USB and run: adb reverse tcp:5005 tcp:5005")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = mode == TransportMode.USB_ADB_TCP || host.isNotBlank(),
                onClick = { onConnect(mode, host.trim()) }
            ) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ControlModeButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    width: Dp = 52.dp
) {
    Box(
        modifier = Modifier
            .size(width = width, height = 30.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Accent else ControlSurface)
            .pointerInput(selected) {
                detectTapGestures(onTap = { onClick() })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) ControlPlate else Color.White,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun KeyboardControlPanel(input: InputStateHolder, modifier: Modifier = Modifier) {
    var shifted by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        val keyHeight = ((maxHeight - 40.dp) / 5).coerceIn(28.dp, 44.dp)
        val keySpacing = 4.dp
        val shiftedPunctuation = mapOf(
            "," to "<", "." to ">", "/" to "?", ";" to ":", "'" to "\""
        )
        val displayKey: (String) -> String = { character ->
            if (shifted) shiftedPunctuation[character] ?: character.uppercase() else character
        }
        val print: (String) -> Unit = { character ->
            input.sendKeyboardText(displayKey(character))
            if (shifted) shifted = false
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(keySpacing)
        ) {
            Text(
                "WIRELESS KEYBOARD | tap keys to type on your PC",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1
            )
            Row(horizontalArrangement = Arrangement.spacedBy(keySpacing)) {
                val numberKeys = listOf(
                    "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
                    "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")"
                )
                numberKeys.forEach { (normal, shiftedValue) ->
                    KeyboardKeyButton(
                        label = if (shifted) shiftedValue else normal,
                        onClick = { print(if (shifted) shiftedValue else normal) },
                        modifier = Modifier.weight(1f),
                        height = keyHeight
                    )
                }
                KeyboardKeyButton(
                    label = "BKSP",
                    onClick = { input.sendKeyboardKey(8) },
                    modifier = Modifier.weight(1.45f),
                    height = keyHeight
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(keySpacing)) {
                "qwertyuiop".forEach { character ->
                    val key = character.toString()
                    KeyboardKeyButton(
                        label = displayKey(key),
                        onClick = { print(key) },
                        modifier = Modifier.weight(1f),
                        height = keyHeight
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(keySpacing)) {
                "asdfghjkl;'".forEach { character ->
                    val key = character.toString()
                    KeyboardKeyButton(
                        label = displayKey(key),
                        onClick = { print(key) },
                        modifier = Modifier.weight(1f),
                        height = keyHeight
                    )
                }
                KeyboardKeyButton(
                    label = "ENTER",
                    onClick = { input.sendKeyboardKey(13) },
                    modifier = Modifier.weight(1.8f),
                    height = keyHeight,
                    fontSize = 10
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(keySpacing)) {
                KeyboardKeyButton(
                    label = if (shifted) "SHIFT ON" else "SHIFT",
                    onClick = { shifted = !shifted },
                    modifier = Modifier.weight(1.7f),
                    height = keyHeight,
                    fontSize = 10
                )
                "zxcvbnm,./".forEach { character ->
                    val key = character.toString()
                    KeyboardKeyButton(
                        label = displayKey(key),
                        onClick = { print(key) },
                        modifier = Modifier.weight(1f),
                        height = keyHeight
                    )
                }
                KeyboardKeyButton(
                    label = "DEL",
                    onClick = { input.sendKeyboardKey(127) },
                    modifier = Modifier.weight(1.5f),
                    height = keyHeight,
                    fontSize = 10
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(keySpacing)) {
                KeyboardKeyButton(
                    label = "ESC",
                    onClick = { input.sendKeyboardKey(27) },
                    modifier = Modifier.weight(1.2f),
                    height = keyHeight,
                    fontSize = 10
                )
                KeyboardKeyButton(
                    label = "TAB",
                    onClick = { input.sendKeyboardKey(9) },
                    modifier = Modifier.weight(1.2f),
                    height = keyHeight,
                    fontSize = 10
                )
                KeyboardKeyButton(
                    label = "SPACE",
                    onClick = { print(" ") },
                    modifier = Modifier.weight(5f),
                    height = keyHeight,
                    fontSize = 10
                )
                KeyboardKeyButton(
                    label = ",",
                    onClick = { print(",") },
                    modifier = Modifier.weight(1f),
                    height = keyHeight
                )
                KeyboardKeyButton(
                    label = ".",
                    onClick = { print(".") },
                    modifier = Modifier.weight(1f),
                    height = keyHeight
                )
                KeyboardKeyButton(
                    label = "ENTER",
                    onClick = { input.sendKeyboardKey(13) },
                    modifier = Modifier.weight(1.2f),
                    height = keyHeight
                )
            }
        }
    }
}

@Composable
private fun KeyboardKeyButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    height: Dp,
    fontSize: Int = 13
) {
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(8.dp))
            .background(ControlSurface)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontSize = fontSize.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun MouseControlPanel(input: InputStateHolder, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MouseTouchpad(input, Modifier.fillMaxWidth().weight(1f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MouseClickButton(
                input = input,
                label = "LEFT CLICK",
                left = true,
                modifier = Modifier.weight(1f)
            )
            MouseClickButton(
                input = input,
                label = "RIGHT CLICK",
                left = false,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MouseTouchpad(input: InputStateHolder, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(ControlPlate)
            .pointerInput(input) {
                val scrollUnit = 48.dp.toPx()
                val zoomUnit = 36.dp.toPx()
                val swipeThreshold = 64.dp.toPx()
                val touchSlop = viewConfiguration.touchSlop
                var scrollRemainder = Offset.Zero
                var zoomRemainder = 0f
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPosition = down.position
                    var previousPosition = down.position
                    var previousPointerIdA: PointerId? = down.id
                    var previousPointerIdB: PointerId? = null
                    var previousCentroid = down.position
                    var previousPinchDistance = 0f
                    var twoFingerStartCentroid = down.position
                    var twoFingerStartDistance = 0f
                    var maxPointers = 1
                    var pointerCount = 1
                    var moved = false
                    var multiFingerMoved = false
                    var twoFingerMode = 0
                    var threeFingerDelta = Offset.Zero
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        var pressedCount = 0
                        var changeA: androidx.compose.ui.input.pointer.PointerInputChange? = null
                        var changeB: androidx.compose.ui.input.pointer.PointerInputChange? = null
                        var changeC: androidx.compose.ui.input.pointer.PointerInputChange? = null
                        for (change in event.changes) {
                            if (change.pressed) {
                                when (pressedCount) {
                                    0 -> changeA = change
                                    1 -> changeB = change
                                    2 -> changeC = change
                                }
                                pressedCount++
                            }
                        }
                        maxPointers = maxOf(maxPointers, pressedCount)
                        when (pressedCount) {
                            1 -> {
                                val change = checkNotNull(changeA)
                                if (maxPointers == 1) {
                                    if (!moved && (change.position - startPosition).getDistance() > touchSlop) {
                                        moved = true
                                        val dx = ((change.position.x - startPosition.x) * 1.5f).roundToInt()
                                        val dy = ((change.position.y - startPosition.y) * 1.5f).roundToInt()
                                        input.addMouseDelta(dx, dy)
                                    } else if (moved) {
                                        val dx = ((change.position.x - previousPosition.x) * 1.5f).roundToInt()
                                        val dy = ((change.position.y - previousPosition.y) * 1.5f).roundToInt()
                                        input.addMouseDelta(dx, dy)
                                    }
                                }
                                previousPosition = change.position
                                previousPointerIdA = change.id
                                previousPointerIdB = null
                            }
                            2 -> {
                                val first = checkNotNull(changeA)
                                val second = checkNotNull(changeB)
                                val centroid = Offset(
                                    (first.position.x + second.position.x) / 2f,
                                    (first.position.y + second.position.y) / 2f
                                )
                                val distance = (first.position - second.position).getDistance()
                                val samePointers =
                                    (first.id == previousPointerIdA && second.id == previousPointerIdB) ||
                                        (first.id == previousPointerIdB && second.id == previousPointerIdA)
                                if (pointerCount != 2 || !samePointers) {
                                    previousCentroid = centroid
                                    previousPinchDistance = distance
                                    twoFingerStartCentroid = centroid
                                    twoFingerStartDistance = distance
                                    twoFingerMode = 0
                                } else {
                                    val delta = centroid - previousCentroid
                                    val pinchDelta = distance - previousPinchDistance
                                    val accumulatedDelta = centroid - twoFingerStartCentroid
                                    val accumulatedPinch = distance - twoFingerStartDistance
                                    val undecided = twoFingerMode == 0
                                    if (
                                        undecided &&
                                        maxOf(accumulatedDelta.getDistance(), kotlin.math.abs(accumulatedPinch)) > touchSlop
                                    ) {
                                        twoFingerMode = if (
                                            kotlin.math.abs(accumulatedPinch) > accumulatedDelta.getDistance()
                                        ) 2 else 1
                                    }
                                    if (twoFingerMode == 1) {
                                        multiFingerMoved = true
                                        val scrollDelta = if (undecided) accumulatedDelta else delta
                                        scrollRemainder += Offset(-scrollDelta.x / scrollUnit, -scrollDelta.y / scrollUnit)
                                        val horizontal = scrollRemainder.x.toInt()
                                        val vertical = scrollRemainder.y.toInt()
                                        if (horizontal != 0 || vertical != 0) {
                                            input.addMouseScroll(horizontal, vertical)
                                            scrollRemainder -= Offset(horizontal.toFloat(), vertical.toFloat())
                                        }
                                    } else if (twoFingerMode == 2) {
                                        multiFingerMoved = true
                                        zoomRemainder += (if (undecided) accumulatedPinch else pinchDelta) / zoomUnit
                                        val zoomAmount = zoomRemainder.toInt()
                                        if (zoomAmount != 0) {
                                            input.addMouseZoom(zoomAmount)
                                            zoomRemainder -= zoomAmount
                                        }
                                    }
                                    previousCentroid = centroid
                                    previousPinchDistance = distance
                                }
                                previousPointerIdA = first.id
                                previousPointerIdB = second.id
                            }
                            3 -> {
                                val first = checkNotNull(changeA)
                                val second = checkNotNull(changeB)
                                val third = checkNotNull(changeC)
                                val centroid = Offset(
                                    (first.position.x + second.position.x + third.position.x) / 3f,
                                    (first.position.y + second.position.y + third.position.y) / 3f
                                )
                                if (pointerCount == 3) {
                                    threeFingerDelta += centroid - previousCentroid
                                } else {
                                    threeFingerDelta = Offset.Zero
                                }
                                previousCentroid = centroid
                                previousPointerIdA = first.id
                                previousPointerIdB = second.id
                            }
                            else -> {
                                previousPointerIdA = null
                                previousPointerIdB = null
                            }
                        }
                        pointerCount = pressedCount
                        event.changes.forEach { it.consume() }
                        if (pressedCount == 0) break
                    }
                    when {
                        maxPointers == 1 && !moved -> input.requestMouseClick(left = true)
                        maxPointers == 2 && !multiFingerMoved -> input.requestMouseClick(left = false)
                        maxPointers == 3 && threeFingerDelta.getDistance() > swipeThreshold -> {
                            val shortcut = if (
                                kotlin.math.abs(threeFingerDelta.x) > kotlin.math.abs(threeFingerDelta.y)
                            ) {
                                if (threeFingerDelta.x < 0f) 1 else 2
                            } else if (threeFingerDelta.y < 0f) {
                                3
                            } else {
                                4
                            }
                            input.requestMouseShortcut(shortcut)
                        }
                        maxPointers == 3 -> input.requestMouseShortcut(5)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = ControlEdge,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(22.dp.toPx()),
                style = Stroke(2.dp.toPx())
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("MOUSE TOUCHPAD", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(
                "TAP CLICK / DOUBLE-TAP OPEN",
                color = Accent,
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                "2-FINGER SCROLL / RIGHT-CLICK  •  PINCH ZOOM",
                color = Accent,
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                "3-FINGER SWIPE: SWITCH APPS / TASK VIEW / DESKTOP",
                color = Color.LightGray,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun MouseClickButton(
    input: InputStateHolder,
    label: String,
    left: Boolean,
    modifier: Modifier = Modifier
) {
    val isPressed = if (left) input.buttons and (1 shl 14) != 0 else input.buttons and (1 shl 15) != 0
    Box(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isPressed) Accent else ControlSurface)
            .pointerInput(input, left) {
                detectTapGestures(onPress = {
                    input.setMouseButton(left, true)
                    try {
                        tryAwaitRelease()
                    } finally {
                        input.setMouseButton(left, false)
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (isPressed) ControlPlate else Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun AnalogStick(input: InputStateHolder, left: Boolean, diameter: Dp, modifier: Modifier = Modifier) {
    val x = if (left) input.lx else input.rx
    val y = if (left) input.ly else input.ry
    Canvas(
        modifier = modifier.size(diameter).pointerInput(input, left) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                val radius = minOf(this.size.width, this.size.height) * 0.39f
                fun update(position: Offset) {
                    val centerX = this.size.width / 2f
                    val centerY = this.size.height / 2f
                    input.setStick(left, (position.x - centerX) / radius, (centerY - position.y) / radius)
                }
                update(down.position)
                down.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        update(change.position)
                        change.consume()
                    }
                } finally {
                    input.setStick(left, 0f, 0f)
                }
            }
        }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension * 0.47f
        drawCircle(Color(0xFF0C121C), radius, center)
        drawCircle(ControlEdge, radius * 0.96f, center, style = Stroke(1.5.dp.toPx()))
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFF111923), Color(0xFF1D2936), Color(0xFF354456)),
                center = center, radius = radius * 0.9f
            ),
            radius = radius * 0.90f, center = center
        )
        drawCircle(Color(0xFF101823), radius * 0.73f, center, style = Stroke(2.dp.toPx()))
        val thumb = Offset(
            center.x + x / 32767f * radius * 0.53f,
            center.y - y / 32767f * radius * 0.53f
        )
        drawCircle(Color(0xFF0C131D), radius * 0.42f, Offset(thumb.x, thumb.y + 2.dp.toPx()))
        drawCircle(
            brush = Brush.verticalGradient(listOf(Color(0xFFF1F5FA), Color(0xFFB3C0D0))),
            radius = radius * 0.38f, center = thumb
        )
        drawCircle(Color(0xFF8797AA), radius * 0.30f, thumb, style = Stroke(1.dp.toPx()))
        drawCircle(Color(0xFFD1DBE7), radius * 0.25f, thumb)
    }
}

@Composable
private fun AimTouchpad(
    input: InputStateHolder,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(22.dp))
            .background(ControlPlate)
            .pointerInput(input) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val anchor = down.position
                    fun update(position: Offset) {
                        val rangeX = this.size.width * 0.4f
                        val rangeY = this.size.height * 0.4f
                        input.setStick(
                            left = false,
                            x = (position.x - anchor.x) / rangeX,
                            y = (anchor.y - position.y) / rangeY
                        )
                    }
                    update(down.position)
                    down.consume()
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) break
                            update(change.position)
                            change.consume()
                        }
                    } finally {
                        input.setStick(left = false, x = 0f, y = 0f)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = ControlEdge,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(22.dp.toPx()),
                style = Stroke(2.dp.toPx())
            )
            drawLine(
                color = ControlSurface,
                start = Offset(size.width * 0.22f, size.height / 2f),
                end = Offset(size.width * 0.78f, size.height / 2f),
                strokeWidth = 1.dp.toPx()
            )
            drawLine(
                color = ControlSurface,
                start = Offset(size.width / 2f, size.height * 0.22f),
                end = Offset(size.width / 2f, size.height * 0.78f),
                strokeWidth = 1.dp.toPx()
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("TOUCHPAD", color = Color.White, style = MaterialTheme.typography.labelMedium)
            Text("SWIPE TO AIM", color = Accent, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun DPad(input: InputStateHolder, diameter: Dp, modifier: Modifier = Modifier) {
    val pressed = input.buttons
    Box(
        modifier = modifier.size(diameter).pointerInput(input) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pointerId = down.id
                fun update(position: Offset) {
                    val dx = (position.x - this.size.width / 2f) / (this.size.width / 2f)
                    val dy = (position.y - this.size.height / 2f) / (this.size.height / 2f)
                    input.setButton(12, dx < -0.24f)
                    input.setButton(13, dx > 0.24f)
                    input.setButton(10, dy < -0.24f)
                    input.setButton(11, dy > 0.24f)
                }
                update(down.position)
                down.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        update(change.position)
                        change.consume()
                    }
                } finally {
                    input.setButton(10, false)
                    input.setButton(11, false)
                    input.setButton(12, false)
                    input.setButton(13, false)
                }
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * 0.48f
            val armWidth = radius * 0.72f
            val armLength = radius * 1.65f
            drawCircle(Color(0xFF0D141F), radius, center)
            drawCircle(ControlEdge, radius * 0.95f, center, style = Stroke(2.dp.toPx()))
            drawRoundRect(
                Color(0xFF405064),
                topLeft = Offset(center.x - armWidth / 2f, center.y - armLength / 2f),
                size = Size(armWidth, armLength),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(armWidth * 0.22f)
            )
            drawRoundRect(
                Color(0xFF405064),
                topLeft = Offset(center.x - armLength / 2f, center.y - armWidth / 2f),
                size = Size(armLength, armWidth),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(armWidth * 0.22f)
            )
            drawCircle(ControlPlate, radius * 0.28f, center)
        }
        val arrowColor = Color(0xFFD7E3F1)
        Text("▲", modifier = Modifier.align(Alignment.TopCenter).padding(top = diameter * 0.13f), color = if (pressed and (1 shl 10) != 0) Accent else arrowColor)
        Text("▼", modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = diameter * 0.13f), color = if (pressed and (1 shl 11) != 0) Accent else arrowColor)
        Text("◀", modifier = Modifier.align(Alignment.CenterStart).padding(start = diameter * 0.13f), color = if (pressed and (1 shl 12) != 0) Accent else arrowColor)
        Text("▶", modifier = Modifier.align(Alignment.CenterEnd).padding(end = diameter * 0.13f), color = if (pressed and (1 shl 13) != 0) Accent else arrowColor)
    }
}

@Composable
private fun FaceButtons(input: InputStateHolder, buttonSize: Dp, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        SymbolButton(input, 3, buttonSize)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SymbolButton(input, 2, buttonSize)
            SymbolButton(input, 1, buttonSize)
        }
        SymbolButton(input, 0, buttonSize)
    }
}

@Composable
private fun SymbolButton(input: InputStateHolder, bit: Int, diameter: Dp) {
    val view = LocalView.current
    val pressed = input.buttons and (1 shl bit) != 0
    val name = when (bit) {
        0 -> "Cross"
        1 -> "Circle"
        2 -> "Square"
        else -> "Triangle"
    }
    val tint = when (bit) {
        0 -> Color(0xFF91BBFF)
        1 -> Color(0xFFFF929E)
        2 -> Color(0xFFF0A6E4)
        else -> Color(0xFF8FE4C6)
    }
    Canvas(
        Modifier.size(diameter).semantics { contentDescription = name }
            .pointerInput(input, bit) {
                detectTapGestures(onPress = {
                    if (input.hapticsEnabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    input.setButton(bit, true)
                    try { tryAwaitRelease() } finally { input.setButton(bit, false) }
                })
            }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension / 2f
        drawCircle(Color(0xFF101722), r, center)
        drawCircle(
            brush = Brush.verticalGradient(
                if (pressed) listOf(Color(0xFF405A74), Color(0xFF293949))
                else listOf(Color(0xFF49586A), Color(0xFF25303E))
            ),
            radius = r * 0.90f, center = center
        )
        drawCircle(Color(0xFF65768A), r * 0.86f, center, style = Stroke(1.dp.toPx()))
        val d = r * 0.36f
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        when (bit) {
            0 -> {
                drawLine(tint, Offset(center.x - d, center.y - d), Offset(center.x + d, center.y + d), 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(tint, Offset(center.x + d, center.y - d), Offset(center.x - d, center.y + d), 2.dp.toPx(), cap = StrokeCap.Round)
            }
            1 -> drawCircle(tint, d, center, style = stroke)
            2 -> drawRect(tint, Offset(center.x - d, center.y - d), Size(2 * d, 2 * d), style = stroke)
            else -> {
                val triangle = Path().apply {
                    moveTo(center.x, center.y - d * 1.15f)
                    lineTo(center.x + d * 1.12f, center.y + d * 0.8f)
                    lineTo(center.x - d * 1.12f, center.y + d * 0.8f)
                    close()
                }
                drawPath(triangle, tint, style = stroke)
            }
        }
    }
}

@Composable
private fun HoldButton(
    input: InputStateHolder,
    label: String,
    bit: Int,
    width: Dp = 64.dp,
    height: Dp = 38.dp,
    color: Color = ControlSurface,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(14.dp),
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val isPressed = input.buttons and (1 shl bit) != 0
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(if (isPressed) color.copy(alpha = 0.62f) else color)
            .pointerInput(input, bit) {
                detectTapGestures(onPress = {
                    if (input.hapticsEnabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    input.setButton(bit, true)
                    try {
                        tryAwaitRelease()
                    } finally {
                        input.setButton(bit, false)
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun TriggerButton(
    input: InputStateHolder,
    label: String,
    left: Boolean,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val isPressed = if (left) input.lt > 0 else input.rt > 0
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isPressed) Accent else ControlSurface)
            .pointerInput(input, left) {
                detectTapGestures(onPress = {
                    if (input.hapticsEnabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    input.setTrigger(left, 1f)
                    try {
                        tryAwaitRelease()
                    } finally {
                        input.setTrigger(left, 0f)
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (isPressed) ControlPlate else Color.White,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

@Composable
private fun GyroInput(
    enabled: Boolean,
    input: InputStateHolder,
    onYaw: (Float) -> Unit,
    centerYaw: Float
) {
    val context = LocalContext.current
    val latestCenter by rememberUpdatedState(centerYaw)
    val onCurrentYaw by rememberUpdatedState(onYaw)
    val sensorManager = remember(context) { context.getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    DisposableEffect(enabled, sensorManager, input) {
        if (!enabled) {
            input.setGyroX(0f)
            onDispose { }
        } else {
            val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            if (sensor == null) {
                input.setGyroX(0f)
                onDispose { }
            } else {
                val rotation = FloatArray(9)
                val orientation = FloatArray(3)
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        SensorManager.getRotationMatrixFromVector(rotation, event.values)
                        SensorManager.getOrientation(rotation, orientation)
                        val currentYaw = orientation[0]
                        onCurrentYaw(currentYaw)
                        val difference = atan2(
                            sin(currentYaw - latestCenter),
                            cos(currentYaw - latestCenter)
                        )
                        input.setGyroX((difference / 0.7f).coerceIn(-1f, 1f))
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)
                onDispose {
                    sensorManager.unregisterListener(listener)
                    input.setGyroX(0f)
                }
            }
        }
    }
}
