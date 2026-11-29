package org.olcbox.app.vpn.zapret

import java.net.DatagramSocket
import java.net.Socket

internal expect fun setZapretSocketTtl(socket: Socket, ttl: Int): Boolean

/**
 * Binds an outbound Zapret socket to a specific OS interface index (`IP_UNICAST_IF` / `SO_BINDTODEVICE` / `IP_BOUND_IF`),
 * keeping Zapret's raw TCP splits / TTL disorder / OOB packets on the physical adapter instead of looping through TUN.
 */
internal expect fun bindZapretSocketToInterface(socket: Socket, interfaceIndex: Int, ipv6: Boolean = false): Boolean

internal expect fun bindZapretDatagramToInterface(socket: DatagramSocket, interfaceIndex: Int, ipv6: Boolean = false): Boolean
