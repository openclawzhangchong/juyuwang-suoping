// PCRemoteLock - 局域网手机遥控锁屏服务端
// 用 Windows 自带的 .NET Framework 编译器编译，目标机器无需安装任何依赖。
// 编译：server\build.cmd
//
// 功能：
//   1. UDP 47474 监听手机广播的发现请求，回送本机信息（电脑名/用户名/IP/TCP端口）
//   2. TCP 47475 接收手机命令：lock(锁屏) sleep(睡眠) shutdown(关机) reboot(重启) ping(探测)
//   3. 开机自启动（写 HKCU Run 注册表键，每次启动自愈）
//   4. 自动添加防火墙放行规则（需要一次 UAC 提权，每天最多尝试一次）
//
// 命令行：
//   PCRemoteLock.exe            后台运行（无窗口）
//   PCRemoteLock.exe --install  配置自启动+防火墙，并后台运行
//   PCRemoteLock.exe --uninstall 停止本程序、移除自启动、删除防火墙规则

using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Microsoft.Win32;
using System.Windows.Forms;

namespace PCRemoteLock
{
    class Program
    {
        const int UDP_PORT = 47474;
        const int TCP_PORT = 47475;
        const string DISCOVER_MAGIC = "PCREMOTELOCK-DISCOVER-V1";
        const string VERSION = "1.0";
        const string FW_RULE_NAME = "PCRemoteLock";
        const string RUN_KEY_NAME = "PCRemoteLock";

        static Mutex _mutex;
        static volatile bool _running = true;
        static readonly object _logLock = new object();

        [DllImport("user32.dll", SetLastError = true)]
        static extern bool LockWorkStation();

        [DllImport("powrprof.dll", SetLastError = true)]
        static extern bool SetSuspendState(bool hibernate, bool forceCritical, bool disableWakeEvent);

        static void Main(string[] args)
        {
            bool install = args.Any(a => a == "--install" || a == "-i");
            bool uninstall = args.Any(a => a == "--uninstall" || a == "-u");

            if (uninstall) { DoUninstall(); return; }

            bool isNew;
            _mutex = new Mutex(true, "PCRemoteLock.SingleInstance", out isNew);
            if (!isNew) return; // 已有实例在运行

            EnsureAutostart();
            EnsureFirewall();
            if (install)
            {
                MessageBox.Show(
                    "PCRemoteLock 配置完成：\n\n" +
                    "· 开机自动启动：已开启\n" +
                    "· 防火墙：已放行（局域网内手机可发现本机）\n\n" +
                    "本程序在后台运行，没有窗口。\n" +
                    "卸载请在 exe 所在目录运行：PCRemoteLock.exe --uninstall",
                    "PCRemoteLock", MessageBoxButtons.OK, MessageBoxIcon.Information);
            }

            Log("服务启动 v" + VERSION + " (UDP=" + UDP_PORT + " TCP=" + TCP_PORT + ") 机器=" + Environment.MachineName);

            Thread udpThread = new Thread(UdpLoop); udpThread.IsBackground = true; udpThread.Start();
            Thread tcpThread = new Thread(TcpLoop); tcpThread.IsBackground = true; tcpThread.Start();

            while (_running) Thread.Sleep(1000);
        }

        // ---------------- 卸载 ----------------

        static void DoUninstall()
        {
            try
            {
                int myPid = Process.GetCurrentProcess().Id;
                foreach (Process p in Process.GetProcessesByName("PCRemoteLock"))
                {
                    if (p.Id == myPid) continue;
                    try { p.Kill(); } catch { }
                }
                RemoveAutostart();
                RunElevated("netsh", "advfirewall firewall delete rule name=\"" + FW_RULE_NAME + "\"", true);
                MessageBox.Show("已卸载：\n· 后台进程已停止\n· 开机自启动已移除\n· 防火墙规则已删除",
                    "PCRemoteLock", MessageBoxButtons.OK, MessageBoxIcon.Information);
            }
            catch (Exception ex)
            {
                MessageBox.Show("卸载出错：" + ex.Message, "PCRemoteLock", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }

        // ---------------- 自启动 ----------------

        static void EnsureAutostart()
        {
            try
            {
                string exe = GetExePath();
                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true))
                {
                    if (key == null) return;
                    string cur = key.GetValue(RUN_KEY_NAME) as string;
                    string want = "\"" + exe + "\" --run";
                    if (cur != want) key.SetValue(RUN_KEY_NAME, want);
                }
            }
            catch (Exception ex) { Log("注册自启动失败: " + ex.Message); }
        }

        static void RemoveAutostart()
        {
            try
            {
                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true))
                {
                    if (key != null) key.DeleteValue(RUN_KEY_NAME, false);
                }
            }
            catch { }
        }

        static string GetExePath()
        {
            try { return Process.GetCurrentProcess().MainModule.FileName; }
            catch { return AssemblyPath(); }
        }

        static string AssemblyPath()
        {
            return System.Reflection.Assembly.GetExecutingAssembly().Location;
        }

        // ---------------- 防火墙 ----------------

        static void EnsureFirewall()
        {
            try
            {
                if (FirewallRuleExists()) return;

                // 每天最多提示一次 UAC，避免每次开机都弹
                string marker = Path.Combine(GetDataDir(), "fw_attempt.txt");
                string today = DateTime.Now.ToString("yyyy-MM-dd");
                if (File.Exists(marker) && File.ReadAllText(marker).Trim() == today)
                {
                    Log("防火墙规则缺失，今天已尝试过提权，跳过");
                    return;
                }
                File.WriteAllText(marker, today);

                string exe = GetExePath();
                bool ok = RunElevated("netsh", "advfirewall firewall add rule name=\"" + FW_RULE_NAME +
                    "\" dir=in action=allow program=\"" + exe + "\" enable=yes profile=any", true);
                if (ok && FirewallRuleExists()) Log("防火墙规则添加成功");
                else Log("防火墙规则添加失败（用户可能取消了UAC提示）");
            }
            catch (Exception ex) { Log("防火墙处理异常: " + ex.Message); }
        }

        static bool FirewallRuleExists()
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo("netsh",
                    "advfirewall firewall show rule name=\"" + FW_RULE_NAME + "\"");
                psi.UseShellExecute = false;
                psi.RedirectStandardOutput = true;
                psi.CreateNoWindow = true;
                using (Process p = Process.Start(psi))
                {
                    string output = p.StandardOutput.ReadToEnd();
                    p.WaitForExit(10000);
                    return p.ExitCode == 0 && output.Contains(FW_RULE_NAME);
                }
            }
            catch { return false; }
        }

        static bool RunElevated(string exe, string args, bool wait)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo();
                psi.FileName = exe;
                psi.Arguments = args;
                psi.UseShellExecute = true;
                psi.Verb = "runas";
                psi.WindowStyle = ProcessWindowStyle.Hidden;
                psi.CreateNoWindow = true;
                Process p = Process.Start(psi);
                if (wait && p != null) p.WaitForExit(15000);
                return true;
            }
            catch { return false; } // 用户取消了 UAC
        }

        // ---------------- UDP 发现 ----------------

        static void UdpLoop()
        {
            while (_running)
            {
                UdpClient udp = null;
                try
                {
                    udp = new UdpClient(UDP_PORT);
                    while (_running)
                    {
                        IPEndPoint remote = new IPEndPoint(IPAddress.Any, 0);
                        byte[] data;
                        try
                        {
                            data = udp.Receive(ref remote);
                        }
                        catch (SocketException)
                        {
                            continue; // ICMP 噪声（如 10054），不影响后续收包
                        }
                        string msg = Encoding.UTF8.GetString(data);
                        if (msg.StartsWith(DISCOVER_MAGIC))
                        {
                            byte[] resp = Encoding.UTF8.GetBytes(BuildInfoJson());
                            udp.Send(resp, resp.Length, remote);
                            Log("发现请求 <- " + remote.Address.ToString() + ":" + remote.Port + " 已回应");
                        }
                    }
                }
                catch (Exception ex) { Log("UDP异常: " + ex.Message); }
                finally { if (udp != null) { try { udp.Close(); } catch { } } }
                if (_running) Thread.Sleep(2000);
            }
        }

        // ---------------- TCP 命令 ----------------

        static void TcpLoop()
        {
            while (_running)
            {
                TcpListener listener = null;
                try
                {
                    listener = new TcpListener(IPAddress.Any, TCP_PORT);
                    listener.Start();
                    while (_running)
                    {
                        TcpClient client = listener.AcceptTcpClient();
                        Thread t = new Thread(HandleClient);
                        t.IsBackground = true;
                        t.Start(client);
                    }
                }
                catch (Exception ex) { Log("TCP异常: " + ex.Message); }
                finally { if (listener != null) { try { listener.Stop(); } catch { } } }
                if (_running) Thread.Sleep(2000);
            }
        }

        static void HandleClient(object obj)
        {
            TcpClient client = (TcpClient)obj;
            string cmd = null;
            try
            {
                client.ReceiveTimeout = 3000;
                client.SendTimeout = 3000;
                NetworkStream stream = client.GetStream();

                byte[] buf = new byte[512];
                int total = 0;
                while (total < buf.Length)
                {
                    int n = stream.Read(buf, total, buf.Length - total);
                    if (n <= 0) break;
                    total += n;
                    if (Array.IndexOf(buf, (byte)'\n', 0, total) >= 0) break;
                }
                string req = Encoding.UTF8.GetString(buf, 0, total);
                cmd = ExtractJsonString(req, "cmd");

                string remote = "?";
                try { if (client.Client.RemoteEndPoint != null) remote = client.Client.RemoteEndPoint.ToString(); } catch { }
                Log("命令 <- " + remote + "  cmd=" + (cmd ?? "(空)"));

                string resp = HandleCommand(cmd);
                byte[] outb = Encoding.UTF8.GetBytes(resp + "\n");
                stream.Write(outb, 0, outb.Length);
                stream.Flush();
                Thread.Sleep(150); // 确保回包送达后再执行动作
            }
            catch (Exception ex) { Log("客户端处理异常: " + ex.Message); }
            finally
            {
                try { client.Close(); } catch { }
            }
            Execute(cmd);
        }

        static string HandleCommand(string cmd)
        {
            switch (cmd)
            {
                case "ping":
                case "status":
                    return "{\"ok\":true,\"action\":\"ping\",\"name\":\"" + JEsc(Environment.MachineName) +
                           "\",\"user\":\"" + JEsc(Environment.UserName) + "\",\"version\":\"" + VERSION + "\"}";
                case "lock":
                    return "{\"ok\":true,\"action\":\"lock\"}";
                case "sleep":
                    return "{\"ok\":true,\"action\":\"sleep\"}";
                case "shutdown":
                    return "{\"ok\":true,\"action\":\"shutdown\"}";
                case "reboot":
                    return "{\"ok\":true,\"action\":\"reboot\"}";
                default:
                    return "{\"ok\":false,\"error\":\"unknown_cmd\"}";
            }
        }

        static void Execute(string cmd)
        {
            if (string.IsNullOrEmpty(cmd)) return;
            try
            {
                switch (cmd)
                {
                    case "lock":
                        bool ok = LockWorkStation();
                        Log("锁屏 " + (ok ? "成功" : "失败"));
                        break;
                    case "sleep":
                        Log("执行睡眠");
                        SetSuspendState(false, false, false);
                        break;
                    case "shutdown":
                        Log("执行关机");
                        Process.Start("shutdown", "/s /t 0");
                        break;
                    case "reboot":
                        Log("执行重启");
                        Process.Start("shutdown", "/r /t 0");
                        break;
                }
            }
            catch (Exception ex) { Log("执行 " + cmd + " 失败: " + ex.Message); }
        }

        // ---------------- 信息 JSON ----------------

        static string BuildInfoJson()
        {
            return "{\"app\":\"pc-remote-lock\",\"name\":\"" + JEsc(Environment.MachineName) +
                   "\",\"user\":\"" + JEsc(Environment.UserName) +
                   "\",\"ip\":\"" + JEsc(GetPrimaryIPv4()) +
                   "\",\"tcp\":" + TCP_PORT +
                   ",\"version\":\"" + VERSION + "\"}";
        }

        static string GetPrimaryIPv4()
        {
            try
            {
                using (Socket s = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp))
                {
                    s.Connect(new IPEndPoint(IPAddress.Parse("8.8.8.8"), 53));
                    IPEndPoint ep = s.LocalEndPoint as IPEndPoint;
                    if (ep != null && !ep.Address.Equals(IPAddress.Any)) return ep.Address.ToString();
                }
            }
            catch { }
            try
            {
                foreach (IPAddress ip in Dns.GetHostEntry(Dns.GetHostName()).AddressList)
                    if (ip.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(ip))
                        return ip.ToString();
            }
            catch { }
            return "";
        }

        static string JEsc(string s)
        {
            if (s == null) return "";
            return s.Replace("\\", "\\\\").Replace("\"", "\\\"")
                    .Replace("\n", "\\n").Replace("\r", "\\r").Replace("\t", "\\t");
        }

        static string ExtractJsonString(string json, string key)
        {
            if (string.IsNullOrEmpty(json)) return null;
            string pat = "\"" + key + "\"";
            int i = json.IndexOf(pat, StringComparison.Ordinal);
            if (i < 0) return null;
            i = json.IndexOf(':', i + pat.Length);
            if (i < 0) return null;
            i++;
            while (i < json.Length && (json[i] == ' ' || json[i] == '\t')) i++;
            if (i >= json.Length || json[i] != '"') return null;
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < json.Length)
            {
                char c = json[i];
                if (c == '\\' && i + 1 < json.Length) { sb.Append(json[i + 1]); i += 2; continue; }
                if (c == '"') break;
                sb.Append(c); i++;
            }
            return sb.ToString();
        }

        // ---------------- 日志 ----------------

        static string GetDataDir()
        {
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PCRemoteLock");
            if (!Directory.Exists(dir)) Directory.CreateDirectory(dir);
            return dir;
        }

        static void Log(string msg)
        {
            try
            {
                lock (_logLock)
                {
                    string f = Path.Combine(GetDataDir(), "log.txt");
                    if (File.Exists(f) && new FileInfo(f).Length > 256 * 1024) File.WriteAllText(f, "");
                    File.AppendAllText(f, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + msg + Environment.NewLine);
                }
            }
            catch { }
        }
    }
}
