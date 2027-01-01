package me.capcom.smsgateway.modules.localserver.tls

import java.net.InetAddress

/** @return the [current] addresses of the device that the certificate does not include */
fun missingAddresses(certificate: List<String>, current: List<InetAddress>): List<String> =
    current.mapNotNull { it.hostAddress }.filterNot { it in certificate }
