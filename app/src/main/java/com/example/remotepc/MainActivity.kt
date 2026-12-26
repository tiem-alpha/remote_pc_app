package com.example.remotepc

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.remotepc.ui.theme.RemotePcTheme
import com.freerdp.freerdpcore.domain.BookmarkBase
import com.freerdp.freerdpcore.presentation.SessionActivity
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemotePcTheme { RemotePcApp(applicationContext) }
        }
    }
}

private data class RemoteHost(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val address: String,
    val port: Int = 3389,
    val username: String,
    val password: String,
    val colorDepth: Int = 32,
    val desktopWidth: Int = 0,
    val desktopHeight: Int = 0,
    val sshPort: Int = 22,
    val sshUsername: String = "",
    val sshPrivateKey: String = "",
) {
    val effectiveSshUser: String get() = sshUsername.ifBlank { username }
    val hasSshKey: Boolean get() = sshPrivateKey.isNotBlank()
}

private sealed interface Destination {
    data object Hosts : Destination
    data class Edit(val host: RemoteHost?) : Destination
    data class Manage(val host: RemoteHost) : Destination
    data class Session(val host: RemoteHost) : Destination
}

@Composable
private fun RemotePcApp(context: Context) {
    val store = remember { RemoteHostStore(context) }
    val hosts = remember { mutableStateListOf<RemoteHost>() }
    var destination by remember { mutableStateOf<Destination>(Destination.Hosts) }
    var hostToDelete by remember { mutableStateOf<RemoteHost?>(null) }

    LaunchedEffect(store) {
        val importedKey = importProvisionedSshKey(context, store)
        val loaded = store.readAll().toMutableList()
        if (importedKey != null) {
            if (loaded.isEmpty()) {
                val preset = RemoteHost(
                    name = "Home PC (Tailscale)",
                    address = "100.119.128.100",
                    port = 3390,
                    username = "nguyentiem",
                    password = "",
                    colorDepth = 32,
                    sshPort = 22,
                    sshUsername = "nguyentiem",
                    sshPrivateKey = importedKey,
                )
                store.save(preset)
                loaded.add(preset)
            } else {
                loaded.indices.forEach { idx ->
                    if (!loaded[idx].hasSshKey) {
                        val updated = loaded[idx].copy(sshPrivateKey = importedKey)
                        loaded[idx] = updated
                        store.save(updated)
                    }
                }
            }
        }
        hosts.clear()
        hosts.addAll(loaded)
    }

    when (val screen = destination) {
        Destination.Hosts -> HostListScreen(
            hosts = hosts,
            onAdd = { destination = Destination.Edit(null) },
            onConnect = { destination = Destination.Session(it) },
            onManage = { destination = Destination.Manage(it) },
            onEdit = { destination = Destination.Edit(it) },
            onDelete = { hostToDelete = it },
        )
        is Destination.Edit -> HostEditorScreen(
            host = screen.host,
            defaultSshKey = store.readDefaultSshKey(),
            onBack = { destination = Destination.Hosts },
            onSave = { saved ->
                val oldIndex = hosts.indexOfFirst { it.id == saved.id }
                if (oldIndex >= 0) hosts[oldIndex] = saved else hosts.add(saved)
                store.save(saved)
                destination = Destination.Hosts
            },
        )
        is Destination.Manage -> ManageHostScreen(
            host = screen.host,
            onBack = { destination = Destination.Hosts },
            onConnectRdp = { destination = Destination.Session(screen.host) },
        )
        is Destination.Session -> SessionScreen(
            host = screen.host,
            onClose = { destination = Destination.Hosts },
        )
    }

    hostToDelete?.let { host ->
        AlertDialog(
            onDismissRequest = { hostToDelete = null },
            title = { Text("Xoá máy đã lưu?") },
            text = { Text("Thông tin đăng nhập của ${host.name} cũng sẽ bị xoá khỏi thiết bị này.") },
            confirmButton = {
                TextButton(onClick = {
                    store.delete(host.id)
                    hosts.remove(host)
                    hostToDelete = null
                }) { Text("Xoá") }
            },
            dismissButton = { TextButton(onClick = { hostToDelete = null }) { Text("Huỷ") } },
        )
    }
}

private fun importProvisionedSshKey(context: Context, store: RemoteHostStore): String? {
    val externalDir = context.getExternalFilesDir(null) ?: return null
    val keyFile = File(externalDir, "phone_remote_ed25519")
    if (!keyFile.exists() || !keyFile.isFile) return null
    return runCatching {
        val content = keyFile.readText(StandardCharsets.UTF_8).trim()
        if (content.contains("PRIVATE KEY")) {
            store.saveDefaultSshKey(content)
            keyFile.delete()
            content
        } else {
            null
        }
    }.getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HostListScreen(
    hosts: List<RemoteHost>,
    onAdd: () -> Unit,
    onConnect: (RemoteHost) -> Unit,
    onManage: (RemoteHost) -> Unit,
    onEdit: (RemoteHost) -> Unit,
    onDelete: (RemoteHost) -> Unit,
) {
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Remote PC", fontWeight = FontWeight.SemiBold) },
                actions = { TextButton(onClick = onAdd) { Text("Thêm máy") } },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        if (hosts.isEmpty()) {
            EmptyHosts(modifier = Modifier.padding(padding), onAdd = onAdd)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(hosts, key = { it.id }) { host ->
                    HostCard(
                        host = host,
                        onConnect = { onConnect(host) },
                        onManage = { onManage(host) },
                        onEdit = { onEdit(host) },
                        onDelete = { onDelete(host) },
                    )
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun EmptyHosts(modifier: Modifier, onAdd: () -> Unit) {
    Column(
        modifier = modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(78.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("▣", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onPrimaryContainer) }
        Spacer(Modifier.height(20.dp))
        Text("Chưa có máy nào", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Thêm địa chỉ Tailscale và tài khoản GNOME Remote Desktop của Ubuntu để bắt đầu.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(22.dp))
        Button(onClick = onAdd) { Text("Thêm máy Ubuntu") }
    }
}

@Composable
private fun HostCard(
    host: RemoteHost,
    onConnect: () -> Unit,
    onManage: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(42.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) { Text("PC", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(host.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sshBadge = if (host.hasSshKey) " • SSH Key" else ""
                    Text("${host.address}:${host.port}$sshBadge", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConnect, modifier = Modifier.weight(1f)) { Text("Kết nối") }
                FilledTonalButton(onClick = onManage) { Text("Quản lý") }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) { Text("Sửa") }
                TextButton(onClick = onDelete) { Text("Xoá") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageHostScreen(
    host: RemoteHost,
    onBack: () -> Unit,
    onConnectRdp: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var customCommand by remember { mutableStateOf("") }
    var consoleOutput by remember { mutableStateOf("Sẵn sàng kết nối SSH tới ${host.effectiveSshUser}@${host.address}:${host.sshPort} (${if (host.hasSshKey) "SSH Key" else "Password"}).") }
    var confirmAction by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun execute(label: String, command: String) {
        if (running) return
        running = true
        scope.launch {
            if (TailscaleHelper.isTailscaleAddress(host.address) && !TailscaleHelper.isVpnActive(context)) {
                consoleOutput = "▶ Đang tự bật Tailscale..."
                TailscaleHelper.ensureConnected(context, host.address)
            }
            consoleOutput = "▶ $label...\n$ $command"
            val result = SshManager.runCommand(
                host = host.address,
                port = host.sshPort,
                username = host.effectiveSshUser,
                privateKey = host.sshPrivateKey,
                password = host.password,
                command = command,
            )
            val status = if (result.isSuccess) "✓ Thành công" else "✗ Lỗi (exit ${result.exitCode})"
            consoleOutput = "$status — $label\n\n${result.combinedOutput}"
            running = false
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Quản lý ${host.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { TextButton(onClick = onBack) { Text("Quay lại") } },
                actions = { TextButton(onClick = onConnectRdp) { Text("RDP") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }
            item {
                Text("Thao tác nhanh (SSH)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            execute(
                                "Sửa & Restart RDP",
                                "XDG_RUNTIME_DIR=/run/user/\$(id -u) systemctl --user reset-failed pipewire pipewire.socket wireplumber 2>/dev/null; " +
                                    "XDG_RUNTIME_DIR=/run/user/\$(id -u) systemctl --user restart pipewire.socket pipewire wireplumber gnome-remote-desktop && " +
                                    "XDG_RUNTIME_DIR=/run/user/\$(id -u) systemctl --user is-active pipewire gnome-remote-desktop",
                            )
                        },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text("Sửa & Restart RDP") }
                    FilledTonalButton(
                        onClick = {
                            execute(
                                "Kiểm tra trạng thái",
                                "uptime -p; ip -br a | grep -E 'UP|tailscale'; " +
                                    "echo '--- Services ---'; " +
                                    "XDG_RUNTIME_DIR=/run/user/\$(id -u) systemctl --user is-active pipewire wireplumber gnome-remote-desktop 2>&1",
                            )
                        },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text("Trạng thái PC") }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { execute("Mở khóa màn hình", "loginctl unlock-sessions && echo 'Đã mở khóa màn hình'") },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text("Mở khóa màn hình") }
                    OutlinedButton(
                        onClick = { confirmAction = "Khởi động lại PC" to "sudo reboot" },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text("Khởi động lại") }
                }
            }
            item {
                OutlinedButton(
                    onClick = { confirmAction = "Tắt máy PC" to "sudo poweroff" },
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Tắt máy PC (Poweroff)") }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
            item {
                Text("Chạy lệnh tùy chỉnh", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = customCommand,
                        onValueChange = { customCommand = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("Ví dụ: df -h hoặc htop -n 1") },
                    )
                    Button(
                        onClick = {
                            val cmd = customCommand.trim()
                            if (cmd.isNotEmpty()) execute("Lệnh tùy chỉnh", cmd)
                        },
                        enabled = !running && customCommand.isNotBlank(),
                    ) { Text("Chạy") }
                }
            }
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14171F)),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        if (running) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Đang thực thi qua SSH...", color = Color(0xFFD8DEE9))
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(
                            text = consoleOutput,
                            color = Color(0xFFE5E9F0),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    confirmAction?.let { (title, cmd) ->
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text("Xác nhận $title?") },
            text = { Text("Lệnh '$cmd' sẽ được chạy ngay trên ${host.name}.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAction = null
                    execute(title, cmd)
                }) { Text("Thực hiện") }
            },
            dismissButton = { TextButton(onClick = { confirmAction = null }) { Text("Huỷ") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HostEditorScreen(
    host: RemoteHost?,
    defaultSshKey: String,
    onBack: () -> Unit,
    onSave: (RemoteHost) -> Unit,
) {
    var name by remember(host) { mutableStateOf(host?.name.orEmpty()) }
    var address by remember(host) { mutableStateOf(host?.address.orEmpty()) }
    var port by remember(host) { mutableStateOf(host?.port?.toString() ?: "3390") }
    var username by remember(host) { mutableStateOf(host?.username.orEmpty()) }
    var password by remember(host) { mutableStateOf(host?.password.orEmpty()) }
    var colorDepth by remember(host) { mutableStateOf(host?.colorDepth ?: 32) }
    var sshPort by remember(host) { mutableStateOf(host?.sshPort?.toString() ?: "22") }
    var sshUsername by remember(host) { mutableStateOf(host?.sshUsername.orEmpty()) }
    var sshPrivateKey by remember(host) { mutableStateOf(host?.sshPrivateKey?.ifBlank { defaultSshKey } ?: defaultSshKey) }
    var passwordVisible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        CenterAlignedTopAppBar(
            title = { Text(if (host == null) "Thêm máy Ubuntu" else "Sửa máy") },
            navigationIcon = { TextButton(onClick = onBack) { Text("Huỷ") } },
        )
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(2.dp)) }
            item { Text("Kết nối RDP qua Tailscale", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item { Text("Dùng IP 100.x.x.x hoặc MagicDNS của Ubuntu. Tailscale phải đang được bật trên điện thoại.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { EditorField("Tên hiển thị", name, { name = it }, "Ví dụ: Ubuntu ở nhà") }
            item { EditorField("Địa chỉ", address, { address = it }, "100.119.128.100 hoặc 192.168.0.4") }
            item { EditorField("Cổng RDP", port, { port = it }, "3390", KeyboardOptions(keyboardType = KeyboardType.Number)) }
            item { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
            item { Text("Đăng nhập RDP", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item { EditorField("Tên người dùng", username, { username = it }, "Tài khoản trong GNOME Remote Desktop") }
            item {
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Mật khẩu RDP") },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { passwordVisible = !passwordVisible }) { Text(if (passwordVisible) "Ẩn" else "Hiện") } },
                )
            }
            item { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
            item { Text("Quản lý SSH (tùy chọn)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item { EditorField("Cổng SSH", sshPort, { sshPort = it }, "22", KeyboardOptions(keyboardType = KeyboardType.Number)) }
            item { EditorField("User SSH (để trống sẽ dùng user RDP)", sshUsername, { sshUsername = it }, "nguyentiem") }
            item {
                OutlinedTextField(
                    value = sshPrivateKey,
                    onValueChange = { sshPrivateKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 5,
                    label = { Text("SSH Private Key (OpenSSH / PEM)") },
                    placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----") },
                )
            }
            item { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
            item { Text("Chất lượng", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(16 to "Tiết kiệm", 24 to "Cân bằng", 32 to "Nét").forEach { (depth, label) ->
                        if (depth == colorDepth) Button(onClick = { colorDepth = depth }) { Text(label) }
                        else OutlinedButton(onClick = { colorDepth = depth }) { Text(label) }
                    }
                }
            }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            item {
                Spacer(Modifier.height(4.dp))
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val parsedPort = port.toIntOrNull()
                        val parsedSshPort = sshPort.toIntOrNull() ?: 22
                        error = when {
                            name.isBlank() -> "Hãy nhập tên hiển thị."
                            address.trim().isBlank() -> "Hãy nhập địa chỉ Tailscale."
                            parsedPort == null || parsedPort !in 1..65535 -> "Cổng RDP phải nằm trong khoảng 1–65535."
                            parsedSshPort !in 1..65535 -> "Cổng SSH phải nằm trong khoảng 1–65535."
                            username.isBlank() -> "Hãy nhập tên người dùng."
                            else -> null
                        }
                        if (error == null) {
                            onSave(
                                RemoteHost(
                                    id = host?.id ?: UUID.randomUUID().toString(),
                                    name = name.trim(),
                                    address = address.trim(),
                                    port = parsedPort!!,
                                    username = username.trim(),
                                    password = password,
                                    colorDepth = colorDepth,
                                    sshPort = parsedSshPort,
                                    sshUsername = sshUsername.trim(),
                                    sshPrivateKey = sshPrivateKey.trim(),
                                ),
                            )
                        }
                    },
                ) { Text(if (host == null) "Lưu máy" else "Lưu thay đổi") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun EditorField(label: String, value: String, onChange: (String) -> Unit, hint: String, keyboardOptions: KeyboardOptions = KeyboardOptions.Default) {
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, placeholder = { Text(hint) }, keyboardOptions = keyboardOptions,
    )
}

@Composable
private fun SessionScreen(host: RemoteHost, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var statusText by remember { mutableStateOf("Đang chuẩn bị kết nối...") }
    LaunchedEffect(host.id) {
        if (TailscaleHelper.isTailscaleAddress(host.address) && !TailscaleHelper.isVpnActive(context)) {
            statusText = "Đang tự bật Tailscale..."
            TailscaleHelper.ensureConnected(context, host.address)
        }
        statusText = "Đang mở phiên RDP..."
        context.startActivity(freeRdpIntent(context, host))
        onClose()
    }
    Box(
        Modifier.fillMaxSize().background(Color(0xFF111318)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(14.dp))
            Text(statusText, color = Color(0xFFE5E9F0))
        }
    }
}

/** Opens FreeRDP's maintained Android session activity using an explicit in-app intent. */
private fun freeRdpIntent(context: Context, host: RemoteHost): Intent {
    val bookmark = BookmarkBase().apply {
        setLabel(host.name)
        setHostname(host.address)
        setPort(host.port)
        setUsername(host.username)
        setPassword(host.password)
        activeScreenSettings.setColors(host.colorDepth)
    }
    return Intent(context, SessionActivity::class.java)
        .putExtra(SessionActivity.PARAM_BOOKMARK, bookmark)
}

/** Stores every host record (including the password and SSH key) encrypted with a non-exportable Android Keystore key. */
private class RemoteHostStore(context: Context) {
    private val preferences = context.getSharedPreferences("remote_hosts", Context.MODE_PRIVATE)
    private val crypto = KeystoreCrypto()

    fun readAll(): List<RemoteHost> = preferences.getStringSet("ids", emptySet()).orEmpty().mapNotNull { id ->
        runCatching { preferences.getString("host_$id", null)?.let(crypto::decrypt)?.let(::hostFromJson) }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun save(host: RemoteHost) {
        val ids = preferences.getStringSet("ids", emptySet()).orEmpty().toMutableSet().apply { add(host.id) }
        preferences.edit().putStringSet("ids", ids).putString("host_${host.id}", crypto.encrypt(hostToJson(host))).apply()
    }

    fun delete(id: String) {
        val ids = preferences.getStringSet("ids", emptySet()).orEmpty().toMutableSet().apply { remove(id) }
        preferences.edit().putStringSet("ids", ids).remove("host_$id").apply()
    }

    fun saveDefaultSshKey(key: String) {
        preferences.edit().putString("default_ssh_key", crypto.encrypt(key)).apply()
    }

    fun readDefaultSshKey(): String = runCatching {
        preferences.getString("default_ssh_key", null)?.let(crypto::decrypt).orEmpty()
    }.getOrDefault("")

    private fun hostToJson(host: RemoteHost): String = JSONObject().apply {
        put("id", host.id); put("name", host.name); put("address", host.address); put("port", host.port)
        put("username", host.username); put("password", host.password); put("colorDepth", host.colorDepth)
        put("desktopWidth", host.desktopWidth); put("desktopHeight", host.desktopHeight)
        put("sshPort", host.sshPort); put("sshUsername", host.sshUsername); put("sshPrivateKey", host.sshPrivateKey)
    }.toString()

    private fun hostFromJson(json: String): RemoteHost = JSONObject(json).let {
        RemoteHost(
            id = it.getString("id"),
            name = it.getString("name"),
            address = it.getString("address"),
            port = it.optInt("port", 3389),
            username = it.getString("username"),
            password = it.optString("password", ""),
            colorDepth = it.optInt("colorDepth", 32),
            desktopWidth = it.optInt("desktopWidth"),
            desktopHeight = it.optInt("desktopHeight"),
            sshPort = it.optInt("sshPort", 22),
            sshUsername = it.optString("sshUsername", ""),
            sshPrivateKey = it.optString("sshPrivateKey", ""),
        )
    }
}

private class KeystoreCrypto {
    private val alias = "remote_pc_hosts_v1"
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val payload = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + "." + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        val parts = value.split('.', limit = 2)
        require(parts.size == 2) { "Invalid encrypted host record" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        }
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8)
    }

    private fun key(): SecretKey {
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }
}
