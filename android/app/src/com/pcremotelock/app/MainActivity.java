package com.pcremotelock.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.DhcpInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;

import javax.net.ssl.HttpsURLConnection;

public class MainActivity extends Activity {

    static final int UDP_PORT = 47474;
    static final int TCP_PORT = 47475;
    static final String MAGIC = "PCREMOTELOCK-DISCOVER-V1";
    static final String PREFS = "pclock";
    static final long OFFLINE_AFTER_MS = 12000;
    static final long CHECK_INTERVAL_MS = 24 * 3600 * 1000L; // 每 24 小时静默检查一次更新

    // 项目相关地址（下载链接用 releases/latest，永远指向最新版本）
    static final String REPO_URL = "https://github.com/openclawzhangchong/juyuwang-suoping";
    static final String SITE_URL = "https://openclawzhangchong.github.io/juyuwang-suoping/";
    static final String LATEST_API = "https://api.github.com/repos/openclawzhangchong/juyuwang-suoping/releases/latest";
    static final String APK_DL_URL = "https://github.com/openclawzhangchong/juyuwang-suoping/releases/latest/download/PCRemoteLock.apk";
    static final String EXE_DL_URL = "https://github.com/openclawzhangchong/juyuwang-suoping/releases/latest/download/PCRemoteLock.exe";

    static final String VERSION_NAME = "2.0.0";

    Handler ui;
    SharedPreferences prefs;

    static class Device {
        String name = "", user = "", ip;
        long lastSeen = 0;
    }

    // ip -> device；扫描线程与 UI 线程都会访问，读写都需持锁
    final LinkedHashMap<String, Device> devices = new LinkedHashMap<String, Device>();
    DeviceAdapter adapter;
    ListView list;
    TextView txtStatus, txtSelected, txtVersion;
    volatile boolean scanning = false;
    String selectedIp = null;
    Timer autoTimer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        ui = new Handler(Looper.getMainLooper());
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        selectedIp = prefs.getString("last_ip", null);

        list = (ListView) findViewById(R.id.list_devices);
        txtStatus = (TextView) findViewById(R.id.txt_status);
        txtSelected = (TextView) findViewById(R.id.txt_selected);
        txtVersion = (TextView) findViewById(R.id.txt_version);
        txtVersion.setText("v" + VERSION_NAME + " · 局域网直连 · 免费开源");

        adapter = new DeviceAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                Device d = adapter.itemAt(position);
                if (d == null) return;
                selectedIp = d.ip;
                prefs.edit().putString("last_ip", selectedIp).apply();
                updateSelectedView();
                adapter.notifyDataSetChanged();
                Toast.makeText(MainActivity.this, "已选择 " + displayName(d), Toast.LENGTH_SHORT).show();
            }
        });
        list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> parent, View view, final int position, long id) {
                final Device d = adapter.itemAt(position);
                if (d == null) return true;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(displayName(d) + "  [" + d.ip + "]")
                        .setItems(new CharSequence[]{"测试连接", "忘记设备"}, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    testConnection(d.ip);
                                } else {
                                    Device d2 = adapter.itemAt(position);
                                    if (d2 != null) forgetDevice(d2);
                                }
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return true;
            }
        });

        Button btnScan = (Button) findViewById(R.id.btn_scan);
        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startScan(3000); }
        });

        Button btnAdd = (Button) findViewById(R.id.btn_addip);
        btnAdd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAddIpDialog(); }
        });

        Button btnMore = (Button) findViewById(R.id.btn_more);
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMoreMenu(); }
        });

        Button btnLock = (Button) findViewById(R.id.btn_lock);
        btnLock.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCommand("lock", "锁屏"); }
        });

        Button btnSleep = (Button) findViewById(R.id.btn_sleep);
        btnSleep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCommandConfirm("sleep", "睡眠", "确定要让电脑进入睡眠吗？"); }
        });

        Button btnShutdown = (Button) findViewById(R.id.btn_shutdown);
        btnShutdown.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCommandConfirm("shutdown", "关机", "确定要关闭电脑吗？未保存的内容会丢失！"); }
        });

        Button btnReboot = (Button) findViewById(R.id.btn_reboot);
        btnReboot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCommandConfirm("reboot", "重启", "确定要重启电脑吗？"); }
        });

        loadKnownDevices();
        updateSelectedView();

        // 首次启动使用引导
        if (!prefs.getBoolean("guide_shown", false)) {
            prefs.edit().putBoolean("guide_shown", true).apply();
            showGuideDialog();
        }
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onResume() {
        super.onResume();
        startScan(3000);
        autoTimer = new Timer("auto-scan", true);
        autoTimer.scheduleAtFixedRate(new TimerTask() {
            @Override public void run() { startScan(2500); }
        }, 5000, 5000);
        // 每 24 小时静默检查一次更新
        long last = prefs.getLong("last_check_ms", 0);
        if (System.currentTimeMillis() - last > CHECK_INTERVAL_MS) {
            prefs.edit().putLong("last_check_ms", System.currentTimeMillis()).apply();
            checkUpdate(false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (autoTimer != null) { autoTimer.cancel(); autoTimer = null; }
    }

    // ---------------- 设备持久化 ----------------

    void loadKnownDevices() {
        Set<String> known = prefs.getStringSet("known_ips", null);
        if (known == null) return;
        synchronized (devices) {
            for (String ip : known) {
                if (!devices.containsKey(ip)) {
                    Device d = new Device();
                    d.ip = ip;
                    d.name = ip;
                    devices.put(ip, d);
                }
            }
        }
        adapter.notifyDataSetChanged();
    }

    void rememberDevice(Device d) {
        Set<String> known = prefs.getStringSet("known_ips", null);
        Set<String> copy = known == null ? new HashSet<String>() : new HashSet<String>(known);
        if (!copy.contains(d.ip)) {
            copy.add(d.ip);
            prefs.edit().putStringSet("known_ips", copy).apply();
        }
    }

    void forgetDevice(Device d) {
        synchronized (devices) { devices.remove(d.ip); }
        Set<String> known = prefs.getStringSet("known_ips", null);
        if (known != null) {
            Set<String> copy = new HashSet<String>(known);
            copy.remove(d.ip);
            prefs.edit().putStringSet("known_ips", copy).apply();
        }
        if (selectedIp != null && selectedIp.equals(d.ip)) {
            selectedIp = null;
            prefs.edit().remove("last_ip").apply();
        }
        adapter.notifyDataSetChanged();
        updateSelectedView();
    }

    // ---------------- 扫描 ----------------

    void startScan(final int durationMs) {
        if (scanning) return;
        scanning = true;
        postStatus("正在扫描局域网…");
        new Thread(new Runnable() {
            @Override public void run() {
                DatagramSocket socket = null;
                try {
                    socket = new DatagramSocket();
                    socket.setBroadcast(true);
                    socket.setSoTimeout(400);
                    long deadline = System.currentTimeMillis() + durationMs;
                    long nextSend = 0;
                    byte[] buf = new byte[2048];
                    while (System.currentTimeMillis() < deadline) {
                        long now = System.currentTimeMillis();
                        if (now >= nextSend) {
                            sendProbe(socket, "255.255.255.255");
                            String sub = subnetBroadcast();
                            if (sub != null) sendProbe(socket, sub);
                            ArrayList<String> known;
                            synchronized (devices) { known = new ArrayList<String>(devices.keySet()); }
                            for (String ip : known) sendProbe(socket, ip);
                            nextSend = now + 800;
                        }
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        try {
                            socket.receive(pkt);
                        } catch (java.io.IOException e) {
                            // 超时或 ICMP 噪声（如 WinError 10054）都跳过，不中断整轮扫描
                            continue;
                        }
                        handleReply(new String(pkt.getData(), 0, pkt.getLength(), "UTF-8"),
                                pkt.getAddress().getHostAddress());
                    }
                } catch (Exception e) {
                    postStatus("扫描出错: " + e.getMessage());
                } finally {
                    if (socket != null) socket.close();
                }
                scanning = false;
                refreshOnlineState();
                ui.post(new Runnable() {
                    @Override public void run() {
                        adapter.notifyDataSetChanged();
                        postStatus("共 " + onlineCount() + " 台在线 / " + totalCount() + " 台已保存");
                    }
                });
            }
        }, "scan").start();
    }

    void sendProbe(DatagramSocket socket, String host) {
        try {
            byte[] magic = MAGIC.getBytes("UTF-8");
            socket.send(new DatagramPacket(magic, magic.length, InetAddress.getByName(host), UDP_PORT));
        } catch (Exception e) { /* 单个目标失败不影响整体 */ }
    }

    String subnetBroadcast() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo dhcp = wm == null ? null : wm.getDhcpInfo();
            if (dhcp == null || dhcp.ipAddress == 0) return null;
            int bc = (dhcp.ipAddress & dhcp.netmask) | (~dhcp.netmask);
            return (bc & 0xFF) + "." + ((bc >> 8) & 0xFF) + "." + ((bc >> 16) & 0xFF) + "." + ((bc >> 24) & 0xFF);
        } catch (Exception e) {
            return null;
        }
    }

    void handleReply(String body, String senderIp) {
        try {
            JSONObject o = new JSONObject(body);
            if (!"pc-remote-lock".equals(o.optString("app"))) return;
            synchronized (devices) {
                Device d = devices.get(senderIp);
                if (d == null) {
                    d = new Device();
                    d.ip = senderIp;
                    devices.put(senderIp, d);
                }
                d.name = o.optString("name", senderIp);
                d.user = o.optString("user", "");
                d.lastSeen = System.currentTimeMillis();
            }
            Device d2;
            synchronized (devices) { d2 = devices.get(senderIp); }
            if (d2 != null) rememberDevice(d2);
        } catch (Exception e) { /* 不是本协议的 UDP 包，忽略 */ }
    }

    void refreshOnlineState() {
        long now = System.currentTimeMillis();
        synchronized (devices) {
            for (Device d : devices.values()) {
                if (d.lastSeen > 0 && now - d.lastSeen > OFFLINE_AFTER_MS) {
                    d.lastSeen = 0; // 离线
                }
            }
        }
    }

    int onlineCount() {
        synchronized (devices) {
            int n = 0;
            for (Device d : devices.values()) if (d.lastSeen > 0) n++;
            return n;
        }
    }

    int totalCount() {
        synchronized (devices) { return devices.size(); }
    }

    // ---------------- 命令 ----------------

    Device selectedDevice() {
        if (selectedIp == null) return null;
        synchronized (devices) { return devices.get(selectedIp); }
    }

    String displayName(Device d) {
        if (d.user != null && d.user.length() > 0) return d.name + "（" + d.user + "）";
        return d.name;
    }

    void doCommandConfirm(final String cmd, final String label, final String message) {
        Device d = selectedDevice();
        if (d == null) { toast("请先点击列表选择一台电脑"); return; }
        new AlertDialog.Builder(this)
                .setTitle(label + " - " + displayName(d))
                .setMessage(message)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        sendCommand(selectedIp, cmd, label);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void doCommand(String cmd, String label) {
        Device d = selectedDevice();
        if (d == null) { toast("请先点击列表选择一台电脑"); return; }
        sendCommand(selectedIp, cmd, label);
    }

    void sendCommand(final String ip, final String cmd, final String label) {
        toast("正在发送" + label + "指令…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(ip, TCP_PORT), 2500);
                    s.setSoTimeout(3000);
                    s.getOutputStream().write(("{\"cmd\":\"" + cmd + "\"}\n").getBytes("UTF-8"));
                    s.getOutputStream().flush();
                    byte[] buf = new byte[1024];
                    int n = 0;
                    try { n = s.getInputStream().read(buf); } catch (SocketTimeoutException e) { /* 没回包 */ }
                    s.close();
                    if (n <= 0) { toastUi(label + "指令已发送（未收到确认）"); return; }
                    String resp = new String(buf, 0, n, "UTF-8").trim();
                    JSONObject o = new JSONObject(resp);
                    if (o.optBoolean("ok", false)) {
                        toastUi(label + "成功 ✓");
                    } else {
                        toastUi("电脑返回错误，指令未执行");
                    }
                } catch (Exception e) {
                    toastUi(label + "失败：无法连接 " + ip + "\n请确认电脑端服务已运行");
                }
            }
        }, "cmd-" + cmd).start();
    }

    void testConnection(final String ip) {
        toast("正在测试连接 " + ip + " …");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(ip, TCP_PORT), 2500);
                    s.setSoTimeout(3000);
                    s.getOutputStream().write("{\"cmd\":\"ping\"}\n".getBytes("UTF-8"));
                    s.getOutputStream().flush();
                    byte[] buf = new byte[1024];
                    int n = s.getInputStream().read(buf);
                    s.close();
                    if (n <= 0) { toastUi("测试失败：电脑无响应"); return; }
                    JSONObject o = new JSONObject(new String(buf, 0, n, "UTF-8").trim());
                    if (o.optBoolean("ok", false)) {
                        toastUi("连接成功 ✓  " + o.optString("name", "?") + "（服务 v" + o.optString("version", "?") + "）");
                    } else {
                        toastUi("测试失败：电脑返回错误");
                    }
                } catch (Exception e) {
                    toastUi("连接失败：" + ip + "\n请确认电脑端服务已运行、防火墙已放行");
                }
            }
        }, "test-conn").start();
    }

    // ---------------- 手动添加 IP ----------------

    void showAddIpDialog() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("例如 192.168.1.100");
        input.setText(prefs.getString("last_added_ip", ""));
        new AlertDialog.Builder(this)
                .setTitle("手动添加电脑 IP")
                .setMessage("当路由器开启了“AP隔离”导致扫描不到时，可直接输入电脑的 IP 地址")
                .setView(input)
                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String ip = input.getText().toString().trim();
                        if (!ip.matches("(\\d{1,3}\\.){3}\\d{1,3}")) {
                            toast("IP 格式不正确");
                            return;
                        }
                        prefs.edit().putString("last_added_ip", ip).apply();
                        synchronized (devices) {
                            if (!devices.containsKey(ip)) {
                                Device d = new Device();
                                d.ip = ip;
                                d.name = ip;
                                devices.put(ip, d);
                            }
                        }
                        Device d;
                        synchronized (devices) { d = devices.get(ip); }
                        if (d != null) rememberDevice(d);
                        adapter.notifyDataSetChanged();
                        startScan(2500);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 更多菜单 / 帮助 / 关于 ----------------

    void showMoreMenu() {
        new AlertDialog.Builder(this)
                .setTitle("更多")
                .setItems(new CharSequence[]{
                        "检查更新", "下载电脑端服务（exe）", "使用帮助", "关于"
                }, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) checkUpdate(true);
                        else if (which == 1) showServerDownloadDialog();
                        else if (which == 2) showHelpDialog();
                        else showAboutDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showGuideDialog() {
        new AlertDialog.Builder(this)
                .setTitle("欢迎使用电脑遥控锁")
                .setMessage("三步即可使用：\n\n" +
                        "① 电脑上下载 PCRemoteLock.exe 和 install.cmd，放到固定目录\n" +
                        "② 双击 install.cmd，弹窗点“是”（完成自启动+防火墙）\n" +
                        "③ 手机连同一个 WiFi，扫描到电脑后点击选择，按按钮即可\n\n" +
                        "提示：电脑上必须先运行服务端，手机才能发现它。")
                .setPositiveButton("下载电脑端服务", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(EXE_DL_URL);
                    }
                })
                .setNeutralButton("复制电脑端链接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        copyLink("电脑端服务下载链接", EXE_DL_URL);
                    }
                })
                .setNegativeButton("开始使用", null)
                .show();
    }

    void showServerDownloadDialog() {
        new AlertDialog.Builder(this)
                .setTitle("下载电脑端服务")
                .setMessage("电脑上必须安装服务端才能被手机控制。\n\n" +
                        "① 点下方按钮下载 PCRemoteLock.exe（同时请到官网/仓库下载 install.cmd）\n" +
                        "② exe 和 install.cmd 放到同一个固定目录（如 D:\\PCRemoteLock）\n" +
                        "③ 双击 install.cmd → UAC 弹窗点“是” → 完成后台运行+开机自启+防火墙放行\n\n" +
                        "下载链接可一键复制到电脑浏览器打开。")
                .setPositiveButton("下载 PCRemoteLock.exe", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(EXE_DL_URL);
                    }
                })
                .setNeutralButton("复制下载链接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        copyLink("电脑端服务下载链接", EXE_DL_URL);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    void showHelpDialog() {
        new AlertDialog.Builder(this)
                .setTitle("使用帮助")
                .setMessage("【扫描】打开 APP 自动扫描；也可点“扫描”手动刷新\n\n" +
                        "【选择】点击列表中的电脑，顶部显示“当前选择”\n\n" +
                        "【控制】锁屏=立即生效；睡眠/关机/重启=需二次确认\n\n" +
                        "【长按列表】测试连接 / 忘记设备\n\n" +
                        "【添加IP】路由器开了 AP 隔离扫不到时手动输入电脑 IP\n\n" +
                        "【扫不到？】先确认电脑端服务在运行、防火墙已放行（电脑上运行 install.cmd）\n\n" +
                        "更多说明请访问官网或 GitHub 仓库的 README。")
                .setPositiveButton("打开官网", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(SITE_URL);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    void showAboutDialog() {
        new AlertDialog.Builder(this)
                .setTitle("关于")
                .setMessage("电脑遥控锁 PCRemoteLock\n" +
                        "当前版本 v" + VERSION_NAME + "\n\n" +
                        "局域网内手机一键锁屏/睡眠/关机/重启 Windows 电脑。\n" +
                        "通信全程局域网直连，不经过任何外部服务器。\n\n" +
                        "开源免费 · minSdk 21（Android 5.0+） · targetSdk 34")
                .setPositiveButton("打开 GitHub 项目", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(REPO_URL);
                    }
                })
                .setNeutralButton("打开官网", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(SITE_URL);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ---------------- 检查更新 ----------------

    long parseVersionCode(String tag) {
        if (tag == null) return 0;
        String s = tag.toLowerCase().trim();
        if (s.startsWith("v")) s = s.substring(1);
        String[] parts = s.split("\\.");
        int[] mult = {10000, 100, 1};
        long code = 0;
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try { code += Long.parseLong(parts[i].trim()) * mult[i]; } catch (NumberFormatException e) { /* 忽略非数字段 */ }
        }
        return code;
    }

    void checkUpdate(final boolean manual) {
        if (manual) toast("正在检查更新…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection conn = (HttpURLConnection) new URL(LATEST_API).openConnection();
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                    conn.setRequestProperty("User-Agent", "PCRemoteLock-App");
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(8000);
                    int code = conn.getResponseCode();
                    if (code != 200) throw new IllegalStateException("HTTP " + code);
                    InputStream in = conn.getInputStream();
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                    in.close();
                    conn.disconnect();

                    JSONObject rel = new JSONObject(bo.toString("UTF-8"));
                    final String tag = rel.optString("tag_name", "");
                    final String notes = rel.optString("body", "");
                    final long latest = parseVersionCode(tag);
                    final long current = parseVersionCode(VERSION_NAME);
                    if (latest > current) {
                        ui.post(new Runnable() {
                            @Override public void run() { showUpdateDialog(tag, notes); }
                        });
                    } else if (manual) {
                        toastUi("已是最新版本 v" + VERSION_NAME);
                    }
                } catch (Exception e) {
                    if (manual) toastUi("检查更新失败：无法访问 GitHub\n请稍后再试或到官网手动下载");
                }
            }
        }, "check-update").start();
    }

    void showUpdateDialog(String tag, String notes) {
        String msg = "发现新版本：" + tag + "\n当前版本：v" + VERSION_NAME + "\n\n";
        if (notes != null && notes.length() > 0) {
            String body = notes.length() > 800 ? notes.substring(0, 800) + "\n…" : notes;
            msg += body;
        }
        new AlertDialog.Builder(this)
                .setTitle("🔄 有新版本")
                .setMessage(msg)
                .setPositiveButton("立即更新", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        openUrl(APK_DL_URL);
                        toast("已打开下载页，下载完成后点击安装即可覆盖升级");
                    }
                })
                .setNeutralButton("复制 APK 链接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        copyLink("APK 下载链接", APK_DL_URL);
                    }
                })
                .setNegativeButton("暂不更新", null)
                .show();
    }

    // ---------------- 打开链接 / 复制 ----------------

    void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            copyLink("链接", url);
            toast("未找到可用的浏览器，链接已复制到剪贴板");
        }
    }

    void copyLink(String label, String url) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText(label, url));
            toast("链接已复制 ✓\n" + url);
        } catch (Exception e) {
            toast("复制失败：" + url);
        }
    }

    // ---------------- UI 杂项 ----------------

    void updateSelectedView() {
        Device d = selectedDevice();
        if (d == null) {
            txtSelected.setText("未选择电脑（点击列表选择）");
        } else {
            String state = d.lastSeen > 0 ? "在线" : "离线";
            txtSelected.setText("当前选择：" + displayName(d) + "  [" + d.ip + "] " + state);
        }
    }

    void postStatus(final String s) {
        ui.post(new Runnable() {
            @Override public void run() { txtStatus.setText(s); }
        });
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    void toastUi(final String s) {
        ui.post(new Runnable() {
            @Override public void run() { toast(s); }
        });
    }

    // ---------------- 列表适配器 ----------------

    class DeviceAdapter extends BaseAdapter {
        private final ArrayList<Device> snapshot = new ArrayList<Device>();

        void rebuildSnapshot() {
            synchronized (devices) {
                snapshot.clear();
                snapshot.addAll(devices.values());
                Collections.sort(snapshot, new Comparator<Device>() {
                    @Override public int compare(Device a, Device b) {
                        // 在线的排前面，其次按最近发现时间倒序
                        long la = a.lastSeen, lb = b.lastSeen;
                        if ((la > 0) != (lb > 0)) return la > 0 ? -1 : 1;
                        if (la != lb) return la > lb ? -1 : 1;
                        return a.ip.compareTo(b.ip);
                    }
                });
            }
        }

        Device itemAt(int position) {
            return position >= 0 && position < snapshot.size() ? snapshot.get(position) : null;
        }

        @Override public int getCount() { rebuildSnapshot(); return snapshot.size(); }
        @Override public Object getItem(int position) { return itemAt(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(MainActivity.this).inflate(R.layout.device_row, parent, false);
            }
            Device d = itemAt(position);
            if (d == null) return row;

            TextView name = (TextView) row.findViewById(R.id.txt_name);
            TextView sub = (TextView) row.findViewById(R.id.txt_sub);
            TextView state = (TextView) row.findViewById(R.id.txt_state);

            name.setText(d.lastSeen > 0 ? "● " + d.name : "○ " + d.name);
            sub.setText((d.user == null || d.user.length() == 0 ? "未知用户" : d.user) + "  ·  " + d.ip);
            boolean online = d.lastSeen > 0;
            state.setText(online ? "在线" : "离线");
            state.setTextColor(online ? Color.parseColor("#2E7D32") : Color.parseColor("#999999"));

            boolean selected = d.ip != null && d.ip.equals(selectedIp);
            row.setBackgroundColor(selected ? Color.parseColor("#BBDEFB") : Color.TRANSPARENT);
            return row;
        }
    }
}
