package com.CodeBySonu.VoxSherpa.local.http;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Network interface helper for discovering the device's local Wi-Fi / Hotspot IPv4 address.
 */
public final class NetworkUtils {

    private NetworkUtils() {
    }

    public static String buildLoopbackUrl(int port) {
        return "http://127.0.0.1:" + port;
    }

    public static String buildLanUrl(int port) {
        String ip = getLocalIpv4Address();
        return ip != null ? "http://" + ip + ":" + port : null;
    }

    /**
     * Returns the best local IPv4 address (preferring wlan / hotspot interfaces), or null if unavailable.
     */
    public static String getLocalIpv4Address() {
        String fallbackIp = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return null;
            }
            List<NetworkInterface> list = Collections.list(interfaces);
            for (NetworkInterface nif : list) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
                    continue;
                }
                String ifName = nif.getName() != null ? nif.getName().toLowerCase() : "";
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr.isLoopbackAddress() || addr.isLinkLocalAddress() || !(addr instanceof Inet4Address)) {
                        continue;
                    }
                    String hostAddress = addr.getHostAddress();
                    if (hostAddress == null || hostAddress.isEmpty()) {
                        continue;
                    }
                    if (ifName.startsWith("wlan") || ifName.startsWith("ap") || ifName.startsWith("eth")) {
                        return hostAddress;
                    }
                    if (addr.isSiteLocalAddress() && fallbackIp == null) {
                        fallbackIp = hostAddress;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallbackIp;
    }
}
