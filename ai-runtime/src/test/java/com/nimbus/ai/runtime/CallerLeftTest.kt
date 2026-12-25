package com.nimbus.ai.runtime

import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/**
 * Android freezes Nimbus AI in the background. An app that checks it then gives up and closes the connection, and
 * Nimbus AI answers that connection when it wakes. The failed write must not end the process.
 */
class CallerLeftTest {
    @Test
    fun answeringACallerThatHungUpDoesNotCrash() {
        val uncaught = AtomicReference<Throwable?>()
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { server ->
            val caller = Socket(server.inetAddress, server.localPort)
            val accepted = server.accept()
            caller.setSoLinger(true, 0)
            caller.close()
            Thread.sleep(50)
            val worker = Thread {
                serveCaller(accepted) { repeat(3) { accepted.getOutputStream().write(ByteArray(100_000)) } }
            }
            worker.setUncaughtExceptionHandler { _, error -> uncaught.set(error) }
            worker.start()
            worker.join(5_000)
        }
        assertNull(uncaught.get())
    }
}
