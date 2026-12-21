package com.zero.agent.tv

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Calendar
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Native Google TV / Android TV Remote Protocol v2 client (ports 6467 pairing, 6466 remote).
 * Uses AndroidKeyStore self-signed RSA-2048 certificate so no external dependencies are required.
 */
object GoogleTvRemoteClient {

    private const val TAG = "GoogleTvRemote"
    private const val KEY_ALIAS = "zero_gtv_remote_key_v1"
    private const val PREFS = "zero_gtv_remote"
    private const val KEY_PAIRED_IP = "paired_ip"
    private const val PAIRING_PORT = 6467
    private const val REMOTE_PORT = 6466

    @Volatile
    private var pairingSocket: SSLSocket? = null
    @Volatile
    private var pairingServerCert: X509Certificate? = null
    @Volatile
    private var remoteSocket: SSLSocket? = null
    @Volatile
    private var remoteOut: OutputStream? = null
    @Volatile
    private var remoteConnectedIp: String = ""

    fun isPaired(context: Context): Boolean =
        getPairedIp(context).isNotBlank()

    fun getPairedIp(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PAIRED_IP, "") ?: ""

    fun clearPairing(context: Context) {
        closeRemote()
        closePairing()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PAIRED_IP).apply()
    }

    private fun ensureKeystoreCert(): Pair<KeyStore, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (!ks.containsAlias(KEY_ALIAS)) {
            val kpg = java.security.KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_RSA,
                "AndroidKeyStore"
            )
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 20) }
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=ZeroHome"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotAfter(end.time)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
            ks.load(null)
        }
        val cert = ks.getCertificate(KEY_ALIAS) as X509Certificate
        return ks to cert
    }

    private fun buildSslContext(): Pair<SSLContext, X509Certificate> {
        val (ks, cert) = ensureKeystoreCert()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, null)
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, trustAll, SecureRandom())
        return ctx to cert
    }

    /** Step 1: Connect to TV port 6467 so TV displays the 6-character HEX pairing PIN. */
    suspend fun startPairing(tvIp: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanIp = tvIp.trim()
        if (cleanIp.isBlank()) return@withContext false to "Enter TV IP address first."
        closePairing()
        runCatching {
            val (sslCtx, _) = buildSslContext()
            val sock = sslCtx.socketFactory.createSocket() as SSLSocket
            sock.connect(InetSocketAddress(cleanIp, PAIRING_PORT), 4000)
            sock.soTimeout = 15_000
            sock.startHandshake()
            val serverCert = sock.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: return@withContext false to "Could not read TV TLS certificate."
            pairingSocket = sock
            pairingServerCert = serverCert

            val out = sock.outputStream
            val inp = sock.inputStream

            // PairingRequest (field 10)
            val req = pbMsg {
                writeBytesField(10, pbMsg {
                    writeStringField(1, "atvremote")
                    writeStringField(2, "Zero Home")
                })
                writeVarintField(1, 2) // protocol_version = 2
                writeVarintField(2, 200) // status = STATUS_OK
            }
            writeFrame(out, req)
            readFrame(inp) // PairingRequestAck

            // PairingOption (field 20)
            val opt = pbMsg {
                writeBytesField(20, pbMsg {
                    writeBytesField(1, pbMsg {
                        writeVarintField(1, 3) // ENCODING_TYPE_HEXADECIMAL
                        writeVarintField(2, 6) // symbol_length = 6
                    })
                    writeVarintField(3, 1) // ROLE_TYPE_INPUT
                })
                writeVarintField(1, 2)
                writeVarintField(2, 200)
            }
            writeFrame(out, opt)
            readFrame(inp) // PairingOption

            // PairingConfiguration (field 30)
            val cfg = pbMsg {
                writeBytesField(30, pbMsg {
                    writeBytesField(1, pbMsg {
                        writeVarintField(1, 3) // ENCODING_TYPE_HEXADECIMAL
                        writeVarintField(2, 6)
                    })
                    writeVarintField(2, 1) // client_role = ROLE_TYPE_INPUT
                })
                writeVarintField(1, 2)
                writeVarintField(2, 200)
            }
            writeFrame(out, cfg)
            readFrame(inp) // PairingConfigurationAck

            true to "Check your TV screen for the 6-character Google TV pairing code!"
        }.getOrElse {
            closePairing()
            false to "Google TV pairing start failed (${it.message})"
        }
    }

    /** Step 2: Send SHA-256 secret using the 6-character HEX code displayed on TV. */
    suspend fun finishPairing(context: Context, tvIp: String, hexCode: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val cleanCode = hexCode.trim().uppercase().replace(" ", "")
            if (cleanCode.length != 6 || cleanCode.any { it !in "0123456789ABCDEF" }) {
                return@withContext false to "Enter the 6-character HEX code shown on TV."
            }
            val sock = pairingSocket ?: return@withContext false to "Start Google TV pairing first."
            val serverCert = pairingServerCert ?: return@withContext false to "Missing TV certificate."
            runCatching {
                val (_, clientCert) = ensureKeystoreCert()
                val cKey = clientCert.publicKey as RSAPublicKey
                val sKey = serverCert.publicKey as RSAPublicKey

                val codeBytes = ByteArray(3) { i ->
                    cleanCode.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
                val md = MessageDigest.getInstance("SHA-256")
                md.update(stripLeadingZero(cKey.modulus.toByteArray()))
                md.update(stripLeadingZero(cKey.publicExponent.toByteArray()))
                md.update(stripLeadingZero(sKey.modulus.toByteArray()))
                md.update(stripLeadingZero(sKey.publicExponent.toByteArray()))
                md.update(codeBytes, 1, 2)
                val digest = md.digest()

                if (digest[0] != codeBytes[0]) {
                    return@withContext false to "Wrong pairing code. Check the 6-char code on TV."
                }

                val secret = pbMsg {
                    writeBytesField(40, pbMsg {
                        writeBytesField(1, digest)
                    })
                    writeVarintField(1, 2)
                    writeVarintField(2, 200)
                }
                writeFrame(sock.outputStream, secret)
                val ack = readFrame(sock.inputStream)
                closePairing()
                if (ack != null && ack.isNotEmpty()) {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_PAIRED_IP, tvIp.trim())
                        .apply()
                    true to "Google TV Remote v2 paired! Full native remote ready."
                } else {
                    false to "TV rejected pairing secret."
                }
            }.getOrElse {
                closePairing()
                false to "Google TV pairing error (${it.message})"
            }
        }

    /** Send a native Android TV RemoteKeyInject keycode over TLS port 6466. */
    fun sendKeySync(context: Context, keyName: String, count: Int = 1, gapMs: Long = 120L): Boolean {
        val ip = getPairedIp(context)
        if (ip.isBlank()) return false
        val code = mapKeyCode(keyName) ?: return false
        return runCatching {
            ensureRemoteConnected(ip)
            val out = remoteOut ?: return false
            val safeCount = count.coerceIn(1, 15)
            for (i in 1..safeCount) {
                val frame = pbMsg {
                    writeBytesField(10, pbMsg {
                        writeVarintField(1, code)
                        writeVarintField(2, 3) // SHORT press
                    })
                }
                writeFrame(out, frame)
                if (i < safeCount) Thread.sleep(gapMs)
            }
            true
        }.getOrElse {
            Log.w(TAG, "sendKeySync failed: ${it.message}")
            closeRemote()
            false
        }
    }

    private fun ensureRemoteConnected(ip: String) {
        val existing = remoteSocket
        if (existing != null && existing.isConnected && !existing.isClosed && remoteConnectedIp == ip) {
            return
        }
        closeRemote()
        val (sslCtx, _) = buildSslContext()
        val sock = sslCtx.socketFactory.createSocket() as SSLSocket
        sock.connect(InetSocketAddress(ip, REMOTE_PORT), 3500)
        sock.soTimeout = 4000
        sock.startHandshake()
        val out = sock.outputStream
        val inp = sock.inputStream

        // Handle initial RemoteConfigure handshake
        runCatching { readFrame(inp) }
        val cfg = pbMsg {
            writeBytesField(1, pbMsg {
                writeVarintField(1, 622)
                writeBytesField(2, pbMsg {
                    writeStringField(1, "Zero Home")
                    writeStringField(2, "Google")
                    writeVarintField(3, 1)
                    writeStringField(4, "1.0")
                    writeStringField(5, "com.zero.agent")
                    writeStringField(6, "1.0")
                })
            })
        }
        writeFrame(out, cfg)
        runCatching { readFrame(inp) }

        val active = pbMsg {
            writeBytesField(2, pbMsg {
                writeVarintField(1, 622)
            })
        }
        writeFrame(out, active)

        remoteSocket = sock
        remoteOut = out
        remoteConnectedIp = ip
    }

    private fun mapKeyCode(key: String): Int? = when (key.trim().lowercase()) {
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ok", "center", "enter", "select" -> KeyEvent.KEYCODE_DPAD_CENTER
        "back" -> KeyEvent.KEYCODE_BACK
        "home" -> KeyEvent.KEYCODE_HOME
        "menu" -> KeyEvent.KEYCODE_MENU
        "recents" -> KeyEvent.KEYCODE_APP_SWITCH
        "volume_up" -> KeyEvent.KEYCODE_VOLUME_UP
        "volume_down" -> KeyEvent.KEYCODE_VOLUME_DOWN
        "mute" -> KeyEvent.KEYCODE_VOLUME_MUTE
        "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
        "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
        "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
        "prev", "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        "source", "input" -> KeyEvent.KEYCODE_TV_INPUT
        "power", "sleep" -> KeyEvent.KEYCODE_POWER
        "settings" -> KeyEvent.KEYCODE_SETTINGS
        "channel_up", "ch_up" -> KeyEvent.KEYCODE_CHANNEL_UP
        "channel_down", "ch_down" -> KeyEvent.KEYCODE_CHANNEL_DOWN
        else -> null
    }

    private fun stripLeadingZero(bytes: ByteArray): ByteArray {
        return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
    }

    private fun closePairing() {
        runCatching { pairingSocket?.close() }
        pairingSocket = null
        pairingServerCert = null
    }

    private fun closeRemote() {
        runCatching { remoteSocket?.close() }
        remoteSocket = null
        remoteOut = null
        remoteConnectedIp = ""
    }

    // --- Minimal Protobuf Wire Encoder / Framing ---
    private fun pbMsg(block: PbWriter.() -> Unit): ByteArray {
        val w = PbWriter()
        w.block()
        return w.toByteArray()
    }

    private class PbWriter {
        private val out = ByteArrayOutputStream()
        fun writeVarintField(field: Int, value: Int) {
            writeVarint((field shl 3) or 0)
            writeVarint(value)
        }
        fun writeStringField(field: Int, value: String) {
            writeBytesField(field, value.toByteArray(Charsets.UTF_8))
        }
        fun writeBytesField(field: Int, value: ByteArray) {
            writeVarint((field shl 3) or 2)
            writeVarint(value.size)
            out.write(value)
        }
        private fun writeVarint(v: Int) {
            var x = v
            while ((x and 0x7F.inv()) != 0) {
                out.write((x and 0x7F) or 0x80)
                x = x ushr 7
            }
            out.write(x and 0x7F)
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun writeFrame(out: OutputStream, payload: ByteArray) {
        val w = ByteArrayOutputStream()
        var x = payload.size
        while ((x and 0x7F.inv()) != 0) {
            w.write((x and 0x7F) or 0x80)
            x = x ushr 7
        }
        w.write(x and 0x7F)
        w.write(payload)
        out.write(w.toByteArray())
        out.flush()
    }

    private fun readFrame(inp: InputStream): ByteArray? {
        var len = 0
        var shift = 0
        while (shift < 32) {
            val b = inp.read()
            if (b == -1) return null
            len = len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (len <= 0 || len > 65536) return ByteArray(0)
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val r = inp.read(buf, read, len - read)
            if (r == -1) break
            read += r
        }
        return buf
    }
}
