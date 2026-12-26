package com.example.remotepc

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Properties

data class SshCommandResult(
    val exitCode: Int,
    val output: String,
    val error: String,
) {
    val isSuccess: Boolean get() = exitCode == 0
    val combinedOutput: String
        get() = buildString {
            if (output.isNotBlank()) append(output.trimEnd())
            if (error.isNotBlank()) {
                if (isNotEmpty()) append("\n")
                append(error.trimEnd())
            }
            if (isEmpty()) append(if (isSuccess) "Hoàn tất (exit 0)." else "Lỗi (exit $exitCode).")
        }
}

object SshManager {
    suspend fun runCommand(
        host: String,
        port: Int,
        username: String,
        privateKey: String,
        password: String,
        command: String,
        timeoutMs: Int = 15_000,
    ): SshCommandResult = withContext(Dispatchers.IO) {
        val jsch = JSch()
        val trimmedKey = privateKey.trim()
        if (trimmedKey.isNotEmpty()) {
            jsch.addIdentity(
                "remote_pc_key",
                trimmedKey.toByteArray(StandardCharsets.UTF_8),
                null,
                null,
            )
        }

        val session = jsch.getSession(username, host, port).apply {
            if (trimmedKey.isEmpty() && password.isNotEmpty()) {
                setPassword(password)
            }
            setConfig(
                Properties().apply {
                    put("StrictHostKeyChecking", "no")
                    put("PreferredAuthentications", "publickey,password,keyboard-interactive")
                },
            )
        }

        try {
            session.connect(timeoutMs)
            val channel = session.openChannel("exec") as ChannelExec
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            channel.setCommand(command)
            channel.outputStream = stdout
            channel.setErrStream(stderr)
            channel.connect(timeoutMs)

            val deadline = System.currentTimeMillis() + 30_000L
            while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }

            val exitCode = if (channel.isClosed) channel.exitStatus else -1
            channel.disconnect()
            SshCommandResult(
                exitCode = exitCode,
                output = stdout.toString(StandardCharsets.UTF_8.name()),
                error = stderr.toString(StandardCharsets.UTF_8.name()),
            )
        } catch (e: Exception) {
            SshCommandResult(
                exitCode = -1,
                output = "",
                error = e.message ?: e.javaClass.simpleName,
            )
        } finally {
            if (session.isConnected) {
                session.disconnect()
            }
        }
    }
}
