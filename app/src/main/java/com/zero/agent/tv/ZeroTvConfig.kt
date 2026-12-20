package com.zero.agent.tv

import android.content.Context
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

object ZeroTvConfig {
    const val DEFAULT_PORT = 8765
    private const val PREFS = "zero_home_tv"
    private const val KEY_ROLE = "device_role"       // "mobile", "tv", or ""
    private const val KEY_TV_IP = "paired_tv_ip"
    private const val KEY_TV_PORT = "paired_tv_port"
    private const val KEY_TV_TOKEN = "paired_tv_token"
    private const val KEY_PAIR_CODE = "tv_pair_code"
    private const val KEY_SERVER_TOKEN = "tv_server_token"

    fun getRole(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ROLE, "") ?: ""

    fun setRole(context: Context, role: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ROLE, role).apply()
    }

    fun getPairedTvIp(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TV_IP, "") ?: ""

    fun getPairedTvPort(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_TV_PORT, DEFAULT_PORT)

    fun getPairedTvToken(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TV_TOKEN, "") ?: ""

    fun savePairedTv(context: Context, ip: String, port: Int, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TV_IP, ip.trim())
            .putInt(KEY_TV_PORT, port)
            .putString(KEY_TV_TOKEN, token)
            .apply()
    }

    fun clearPairedTv(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_TV_IP)
            .remove(KEY_TV_TOKEN)
            .apply()
    }

    fun getOrCreatePairCode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_PAIR_CODE, null)
        if (!existing.isNullOrBlank() && existing.length == 6) return existing
        val generated = (100000 + Random.nextInt(900000)).toString()
        prefs.edit().putString(KEY_PAIR_CODE, generated).apply()
        return generated
    }

    fun regeneratePairCode(context: Context): String {
        val generated = (100000 + Random.nextInt(900000)).toString()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PAIR_CODE, generated)
            .apply()
        return generated
    }

    fun getOrCreateServerToken(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_SERVER_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val token = java.util.UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_SERVER_TOKEN, token).apply()
        return token
    }

    fun getLocalIpAddress(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.")) return ip
                    }
                }
            }
            "Not connected"
        }.getOrDefault("Not connected")
    }
}
