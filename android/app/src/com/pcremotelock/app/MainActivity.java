package com.pcremotelock.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.DhcpInfo;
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

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;

public class MainActivity extends Activity {

    static final int UDP_PORT = 47474;
    static final int TCP_PORT = 47475;
    static final String MAGIC = "PCREMOTELOCK-DISCOVER-V1";
    static final String PREFS = "pclock";
    static final long OFFLINE_AFTER_MS = 12000;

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
    TextView txtStatus, txtSelected;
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
                Device d = adapter.itemAt(position);
                if (d == null) return true;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("忘记这台电脑？")
                        .setMessage("将从列表中移除 " + displayName(d))
                        .setPositiveButton("移除", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                Device d2 = adapter.itemAt(position);
                                if (d2 == null) return;
                                synchronized (devices) { devices.remove(d2.ip); }
                                Set<String> known = prefs.getStringSet("known_ips", null);
                                if (known != null) {
                                    Set<String> copy = new HashSet<String>(known);
                                    copy.remove(d2.ip);
                                    prefs.edit().putStringSet("known_ips", copy).apply();
                                }
                                if (selectedIp != null && selectedIp.equals(d2.ip)) {
                                    selectedIp = null;
                                    prefs.edit().remove("last_ip").apply();
                                }
                                adapter.notifyDataSetChanged();
                                updateSelectedView();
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
        if (d.lastSeen <= 0 && !"ping".equals(cmd)) {
            // 离线设备也允许发送（可能只是广播被路由器挡了），但给出提示
        }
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
