package com.nexora.backend.adapter.storage

import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.PrivateMediaScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.channels.SocketChannel

class ClamAvMediaScanner(private val port: Int) : PrivateMediaScanner {
    init { require(port in 1..65535) }

    override suspend fun isClean(bytes: ByteArray): Boolean {
        val verdict = withTimeoutOrNull(10_000) {
            runInterruptible(Dispatchers.IO) {
                try {
                    SocketChannel.open().use { channel ->
                        channel.connect(InetSocketAddress("127.0.0.1", port))
                        val socket = channel.socket()
                        val output = DataOutputStream(socket.getOutputStream())
                        output.write("zINSTREAM\u0000".toByteArray(Charsets.US_ASCII))
                        output.writeInt(bytes.size)
                        output.write(bytes)
                        output.writeInt(0)
                        output.flush()
                        val input = socket.getInputStream()
                        val reply = ByteArrayOutputStream()
                        while (reply.size() < 1024) {
                            when (val value = input.read()) {
                                0 -> return@use reply.toString(Charsets.US_ASCII)
                                -1 -> break
                                else -> reply.write(value)
                            }
                        }
                        throw MediaStorageUnavailableException()
                    }
                } catch (_: IOException) {
                    throw MediaStorageUnavailableException()
                }
            }
        }
        return when {
            verdict == "stream: OK" -> true
            verdict?.startsWith("stream: ") == true && verdict.endsWith(" FOUND") -> false
            else -> throw MediaStorageUnavailableException()
        }
    }
}
