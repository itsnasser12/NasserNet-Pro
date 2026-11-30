
package com.nassernet.pro

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.IOException

class VpnPacketEngine(
    private val vpnService: VpnService,
    private val onUnexpectedStop: ((String) -> Unit)? = null
) {

    companion object {
        private const val TAG = "NasserNetPacketEngine"
        private const val SESSION_NAME = "NasserNet Pro Firewall"
        private const val MTU = 1500

        private const val IPV4_ADDRESS = "10.111.222.1"
    }

    @Volatile
    private var tunnel: ParcelFileDescriptor? = null

    @Volatile
    private var readerThread: Thread? = null

    /**
     * True only while the tunnel exists and its packet-reader thread is alive.
     * This is a best-effort runtime check, not a guarantee that the OS VPN
     * interface is still valid at the exact instant the value is read.
     */
    val isRunning: Boolean
        get() {
            val activeTunnel = tunnel ?: return false
            val activeThread = readerThread ?: return false

            return try {
                activeTunnel.fileDescriptor.valid() && activeThread.isAlive
            } catch (_: Exception) {
                false
            }
        }

    @Synchronized
    fun start(): Boolean {
        if (isRunning) {
            return true
        }

        // Clear stale references left by a reader thread that has already ended.
        cleanupStaleState()

        var newTunnel: ParcelFileDescriptor? = null

        try {
            val excludedPackages =
                VpnAppPolicy.getDisallowedPackages(vpnService)

            val builder = vpnService.Builder()
                .setSession(SESSION_NAME)
                .setMtu(MTU)
                .addAddress(IPV4_ADDRESS, 32)
                .addRoute("0.0.0.0", 0)

            for (packageName in excludedPackages) {
                builder.addDisallowedApplication(packageName)
            }

            newTunnel = builder.establish()
                ?: throw IllegalStateException(
                    "Android could not establish the VPN tunnel"
                )

            tunnel = newTunnel

            val activeTunnel = newTunnel
            val thread = Thread(
                {
                    var unexpectedStopReason: String? = null

                    try {
                        ParcelFileDescriptor.AutoCloseInputStream(
                            activeTunnel
                        ).use { input ->
                            val buffer = ByteArray(32767)

                            while (!Thread.currentThread().isInterrupted) {
                                val bytesRead = input.read(buffer)

                                if (bytesRead < 0) {
                                    unexpectedStopReason =
                                        "VPN tunnel input stream reached end of file"
                                    break
                                }

                                // Packets are intentionally discarded by this firewall.
                            }
                        }
                    } catch (exception: IOException) {
                        // Closing the descriptor is the expected way to stop this reader.
                        // If the descriptor is still current, the read failure was unexpected.
                        if (isCurrentTunnel(activeTunnel)) {
                            unexpectedStopReason =
                                exception.localizedMessage
                                    ?: "VPN packet reader failed"

                            Log.e(
                                TAG,
                                "Unexpected VPN packet-reader error",
                                exception
                            )
                        }
                    } catch (exception: Exception) {
                        unexpectedStopReason =
                            exception.localizedMessage
                                ?: "Unexpected VPN packet-reader failure"

                        Log.e(
                            TAG,
                            "Unexpected VPN packet-reader failure",
                            exception
                        )
                    } finally {
                        val shouldNotify = synchronized(this) {
                            if (tunnel === activeTunnel) {
                                tunnel = null
                                readerThread = null
                                true
                            } else {
                                false
                            }
                        }

                        if (shouldNotify) {
                            val reason = unexpectedStopReason
                                ?: "VPN packet-reader stopped unexpectedly"

                            Log.e(TAG, reason)
                            onUnexpectedStop?.invoke(reason)
                        }
                    }
                },
                "NasserNet-Packet-Reader"
            )

            thread.isDaemon = true
            readerThread = thread
            thread.start()

            // Confirm that the reader actually started before reporting success.
            if (!thread.isAlive) {
                tunnel = null
                readerThread = null

                try {
                    activeTunnel.close()
                } catch (_: IOException) {
                }

                return false
            }

            return true

        } catch (exception: Exception) {
            Log.e(TAG, "Unable to start VPN packet engine", exception)

            try {
                newTunnel?.close()
            } catch (closeException: IOException) {
                Log.w(
                    TAG,
                    "Error closing VPN descriptor after startup failure",
                    closeException
                )
            }

            tunnel = null
            readerThread = null

            return false
        }
    }

    /**
     * Stops the reader by closing its file descriptor. Closing the descriptor
     * unblocks a thread currently waiting in InputStream.read().
     */
    @Synchronized
    fun stop() {
        val activeTunnel = tunnel
        val activeThread = readerThread

        // Clear references first so the reader's finally block recognizes this
        // as an intentional shutdown and does not report an unexpected failure.
        tunnel = null
        readerThread = null

        activeThread?.interrupt()

        try {
            activeTunnel?.close()
        } catch (exception: IOException) {
            Log.w(TAG, "Error while closing VPN tunnel", exception)
        }
    }

    private fun isCurrentTunnel(candidate: ParcelFileDescriptor): Boolean {
        return synchronized(this) {
            tunnel === candidate
        }
    }

    private fun cleanupStaleState() {
        val staleTunnel = tunnel
        val staleThread = readerThread

        if (
            staleThread?.isAlive == true &&
            staleTunnel?.fileDescriptor?.valid() == true
        ) {
            return
        }

        tunnel = null
        readerThread = null

        try {
            staleTunnel?.close()
        } catch (exception: IOException) {
            Log.w(TAG, "Error cleaning up stale VPN tunnel", exception)
        }
    }
}
