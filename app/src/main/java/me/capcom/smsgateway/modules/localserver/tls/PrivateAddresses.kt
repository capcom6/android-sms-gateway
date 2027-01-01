package me.capcom.smsgateway.modules.localserver.tls

import java.net.Inet4Address
import java.net.NetworkInterface

object PrivateAddresses {
    /** All private IPv4 addresses of the active interfaces, loopback excluded. */
    fun list(): List<Inet4Address> =
        NetworkInterface.getNetworkInterfaces()
            ?.asSequence()
            .orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .distinct()
            .toList()
}
