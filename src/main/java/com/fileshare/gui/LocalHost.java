package com.fileshare.gui;

import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;

/** Helpers for the "transfers stay on this computer" rule. */
final class LocalHost {

    private static final String LOOPBACK_IPV4 = "127(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}";

    private LocalHost() {
    }

    /** True only for "localhost" or an IPv4 literal in 127.0.0.0/8 (no DNS lookup is ever done). */
    static boolean isLocalhostText(String host) {
        return host.equalsIgnoreCase("localhost") || host.matches(LOOPBACK_IPV4);
    }

    /** True if the address is loopback or one of this computer's own network addresses. */
    static boolean isThisComputer(InetAddress address) {
        if (address.isLoopbackAddress()) {
            return true;
        }
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                for (InterfaceAddress own : interfaces.nextElement().getInterfaceAddresses()) {
                    if (own.getAddress().equals(address)) {
                        return true;
                    }
                }
            }
        } catch (SocketException e) {
            // treat as "not this computer"
        }
        return false;
    }
}