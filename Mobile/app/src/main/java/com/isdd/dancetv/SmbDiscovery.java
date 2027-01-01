package com.isdd.dancetv;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import jcifs.CIFSContext;
import jcifs.context.SingletonContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/** Read-only LAN discovery: finds SMB hosts, then lists their shares. */
final class SmbDiscovery {
    static final class Share {
        final String url;
        final String host;
        final String name;
        final boolean needsAuth;

        Share(String url, String host, String name, boolean needsAuth) {
            this.url = url;
            this.host = host;
            this.name = name;
            this.needsAuth = needsAuth;
        }

        String title() { return name; }

        String subtitle() {
            return needsAuth ? host + " · 需要用户名密码" : host + " · 可连接";
        }
    }

    interface Listener {
        void progress(String message);
        void found(Share share);
        void done(int hostCount, int shareCount);
    }

    private SmbDiscovery() {}

    static void scan(String user, String password, Listener listener) {
        List<String> hosts = lanHosts();
        if (hosts.isEmpty()) {
            listener.progress("没有找到可用局域网，请检查网线或 Wi-Fi。");
            listener.done(0, 0);
            return;
        }
        listener.progress("发现 " + hosts.size() + " 台 SMB 设备，正在读取共享列表…");
        CIFSContext context = context(user, password);
        int shares = 0;
        for (String host : hosts) {
            try {
                SmbFile[] list;
                String server = "smb://" + host + "/";
                try {
                    list = new SmbFile(server, context).listFiles();
                } catch (jcifs.smb.SmbAuthException denied) {
                    throw denied;
                } catch (java.io.IOException transientError) {
                    // 重建目录对象，重试一次临时读取错误。认证失败不重试。
                    list = new SmbFile(server, context).listFiles();
                }
                if (list == null || list.length == 0) {
                    listener.found(new Share("smb://" + host + "/", host, host, true));
                    shares++;
                    continue;
                }
                for (SmbFile file : list) {
                    String name = trimmed(file.getName());
                    if (name.isEmpty() || name.endsWith("$")) continue;
                    // 不统计歌曲包（曲库几乎都在子目录，根目录数出来没意义）。
                    // 只探测能否列出内容，用来判断是否可能需要登录。
                    boolean needsAuth = false;
                    try {
                        SmbFile[] children = file.listFiles();
                        needsAuth = (children == null);
                    } catch (Exception ignored) {
                        needsAuth = true;
                    }
                    listener.found(new Share("smb://" + host + "/" + name + "/", host, name, needsAuth));
                    shares++;
                }
            } catch (Exception e) {
                android.util.Log.w("DTV-SMB","Share list unavailable: "+e.getClass().getSimpleName());
                listener.found(new Share("smb://" + host + "/", host, host, true));
                shares++;
            }
        }
        listener.done(hosts.size(), shares);
    }

    private static String trimmed(String s) {
        if (s == null) return "";
        String r = s;
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    static CIFSContext context(String user, String password) {
        CIFSContext base = SingletonContext.getInstance();
        if (user == null || user.trim().isEmpty()) return base;
        String domain = null, name = user.trim();
        int slash = Math.max(name.lastIndexOf('\\'), name.lastIndexOf('/'));
        if (slash > 0) {
            domain = name.substring(0, slash);
            name = name.substring(slash + 1);
        }
        return base.withCredentials(new NtlmPasswordAuthenticator(domain, name,
                password == null ? "" : password));
    }

    private static List<String> lanHosts() {
        String subnet = subnet();
        if (subnet == null) return Collections.emptyList();
        ExecutorService pool = Executors.newFixedThreadPool(48);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 1; i < 255; i++) {
            final String ip = subnet + i;
            futures.add(pool.submit(() -> openSmb(ip)));
        }
        List<String> hosts = new ArrayList<>();
        for (Future<String> f : futures) {
            try {
                String ip = f.get();
                if (ip != null) hosts.add(ip);
            } catch (Exception ignored) {}
        }
        pool.shutdownNow();
        Collections.sort(hosts);
        return hosts;
    }

    private static String openSmb(String ip) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, 445), 350);
            return ip;
        } catch (Exception e) {
            return null;
        }
    }

    private static String subnet() {
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                NetworkInterface nic = nics.nextElement();
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) continue;
                Enumeration<InetAddress> addresses = nic.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress a = addresses.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()
                            || a.isLinkLocalAddress()) continue;
                    byte[] b = a.getAddress();
                    return (b[0] & 255) + "." + (b[1] & 255) + "." + (b[2] & 255) + ".";
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
