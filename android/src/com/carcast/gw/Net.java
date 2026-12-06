package com.carcast.gw;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/** 本机局域网 IPv4。多网卡（同时连家庭 Wi-Fi 与热点、或开了 VPN）时按热点网段优先排序。 */
public final class Net {

    /** 全部候选 IPv4，热点/局域网网段排前面，VPN 常见段排后面 */
    public static List<String> ips() {
        List<String> all = collect();
        List<String> lan = new ArrayList<String>();
        List<String> rest = new ArrayList<String>();
        for (String ip : all) {
            if (ip.startsWith("192.168.") || ip.startsWith("10.") || is172(ip)) lan.add(ip);
            else rest.add(ip);
        }
        lan.addAll(rest);
        return lan;
    }

    public static String localIp() {
        List<String> l = ips();
        return l.isEmpty() ? null : l.get(0);
    }

    /** 给自检弹窗用的「网卡名 + IP」清单，便于对照车机热点网段 */
    public static String dump() {
        StringBuilder sb = new StringBuilder();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || ni.isLoopback() || !ni.isUp()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(ni.getName()).append("  ").append(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private static List<String> collect() {
        List<String> all = new ArrayList<String>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || ni.isLoopback() || !ni.isUp()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.length() < 7) continue;
                    if (!all.contains(ip)) all.add(ip);
                }
            }
        } catch (Exception ignored) {
        }
        return all;
    }

    private static boolean is172(String ip) {
        if (!ip.startsWith("172.")) return false;
        try {
            int second = Integer.parseInt(ip.split("\\.")[1]);
            return second >= 16 && second <= 31;
        } catch (Exception e) {
            return false;
        }
    }

    private Net() {}
}
