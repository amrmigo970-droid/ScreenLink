using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;

namespace ScreenLink {

// Windows Firewall, read and written for real.
//
// The COM surface (HNetCfg.FwPolicy2 / HNetCfg.FWRule) is used through reflection because the
// project targets C# 5 and adds no interop assemblies. When COM is unavailable the same three
// rules are written with netsh, which is the same engine behind a command line.
//
// Changing a firewall rule needs an administrator. The running program is not elevated (it is
// a portable exe, started by double click or by Windows), so the change is made by a second
// copy of the program started with "runas": one UAC prompt, it writes the outcome to a file
// and exits. The caller waits for that file, so what the page shows is what happened.
public static class Firewall {
    public const string RuleTcp = "ScreenLink TCP";
    public const string RuleUdp = "ScreenLink UDP";
    public const string RuleApp = "ScreenLink program";
    const string Group = "ScreenLink";

    // NET_FW constants
    const int DirIn = 1;
    const int ActionAllow = 1;
    const int ProtoTcp = 6;
    const int ProtoUdp = 17;
    const int ProtoAny = 256;
    const int AllProfiles = 0x7FFFFFFF;

    static string ResultPath() { return Path.Combine(Path.GetTempPath(), "ScreenLink-fw.json"); }

    static string ExePath() {
        try { return Process.GetCurrentProcess().MainModule.FileName; } catch { }
        try { return Assembly.GetEntryAssembly().Location; } catch { }
        return "";
    }

    // ---------- COM, through reflection ----------

    static object Policy() {
        Type t = Type.GetTypeFromProgID("HNetCfg.FwPolicy2");
        if (t == null) { return null; }
        return Activator.CreateInstance(t);
    }

    static object RulesOf(object pol) {
        if (pol == null) { return null; }
        return pol.GetType().InvokeMember("Rules", BindingFlags.GetProperty, null, pol, null);
    }

    static object Get(object o, string name) {
        try { return o.GetType().InvokeMember(name, BindingFlags.GetProperty, null, o, null); }
        catch { return null; }
    }

    static bool Set(object o, string name, object v) {
        try { o.GetType().InvokeMember(name, BindingFlags.SetProperty, null, o, new object[] { v }); return true; }
        catch { return false; }
    }

    static object FindRule(object rules, string name) {
        if (rules == null) { return null; }
        try { return rules.GetType().InvokeMember("Item", BindingFlags.InvokeMethod, null, rules, new object[] { name }); }
        catch { return null; }
    }

    static bool RemoveRule(object rules, string name) {
        try { rules.GetType().InvokeMember("Remove", BindingFlags.InvokeMethod, null, rules, new object[] { name }); return true; }
        catch { return false; }
    }

    static bool AddRule(object rules, string name, int proto, string ports, string program) {
        Type rt = Type.GetTypeFromProgID("HNetCfg.FWRule");
        if (rt == null) { return false; }
        object r = Activator.CreateInstance(rt);
        Set(r, "Name", name);
        Set(r, "Description", "ScreenLink - the phone reaches this PC");
        Set(r, "Grouping", Group);
        Set(r, "Direction", DirIn);
        Set(r, "Action", ActionAllow);
        Set(r, "Enabled", true);
        Set(r, "Profiles", AllProfiles);
        Set(r, "Protocol", proto);
        Set(r, "EdgeTraversal", false);
        // a rule with every protocol cannot also name ports: Windows rejects the pair
        if (proto != ProtoAny && ports != null && ports.Length > 0) { Set(r, "LocalPorts", ports); }
        if (program != null && program.Length > 0) { Set(r, "ApplicationName", program); }
        try { rules.GetType().InvokeMember("Add", BindingFlags.InvokeMethod, null, rules, new object[] { r }); return true; }
        catch { return false; }
    }

    // the port list of a rule, split the way Windows writes it: "8731,8732" or "8700-8800"
    static bool PortsCover(string ports, int port) {
        if (ports == null || ports.Length == 0) { return false; }
        string[] parts = ports.Split(',');
        for (int i = 0; i < parts.Length; i++) {
            string p = parts[i].Trim();
            if (p.Length == 0) { continue; }
            int dash = p.IndexOf('-');
            if (dash > 0) {
                int a, b;
                if (int.TryParse(p.Substring(0, dash), out a) && int.TryParse(p.Substring(dash + 1), out b) && port >= a && port <= b) { return true; }
            } else {
                int v;
                if (int.TryParse(p, out v) && v == port) { return true; }
            }
        }
        return false;
    }

    static bool Trueish(object o) {
        if (o == null) { return false; }
        if (o is bool) { return (bool)o; }
        try { return Convert.ToBoolean(o); } catch { }
        return false;
    }

    // allowed | blocked | needsadmin | unknown
    public static string Status(int port, out string why) {
        why = "";
        object pol = Policy();
        object rules = RulesOf(pol);
        if (rules == null) {
            // no COM: fall back to netsh, which can only say whether a rule of that name exists
            int code;
            string o = Netsh("advfirewall firewall show rule name=\"" + RuleTcp + "\"", out code);
            if (code != 0) { why = "norule"; return "blocked"; }
            if (o != null && o.IndexOf(port.ToString()) >= 0) { return "allowed"; }
            why = "otherport"; return "blocked";
        }
        // a rule of ours covers everything; so does the one Windows itself creates when he
        // pressed "Allow access" in the popup it shows for a new program
        string[] names = new string[] { RuleApp, "ScreenLink" };
        for (int i = 0; i < names.Length; i++) {
            object own = FindRule(rules, names[i]);
            if (own != null && Trueish(Get(own, "Enabled"))) { return "allowed"; }
        }
        object tcp = FindRule(rules, RuleTcp);
        if (tcp == null) { why = "norule"; return "blocked"; }
        if (!Trueish(Get(tcp, "Enabled"))) { why = "disabled"; return "blocked"; }
        object lp = Get(tcp, "LocalPorts");
        string ports = (lp == null) ? "" : lp.ToString();
        if (PortsCover(ports, port)) { return "allowed"; }
        why = "otherport";
        return "blocked";
    }

    // the rule set, written for real. Only runs in the elevated copy.
    public static bool AllowNow(int port, out string why) {
        why = "";
        object pol = Policy();
        object rules = RulesOf(pol);
        if (rules == null) {
            // netsh fallback: same three rules, same names, delete first so a second click
            // cannot pile up duplicates
            int code;
            string ports = Ports(port);
            Netsh("advfirewall firewall delete rule name=\"" + RuleTcp + "\"", out code);
            Netsh("advfirewall firewall delete rule name=\"" + RuleUdp + "\"", out code);
            Netsh("advfirewall firewall delete rule name=\"" + RuleApp + "\"", out code);
            Netsh("advfirewall firewall add rule name=\"" + RuleTcp + "\" dir=in action=allow protocol=TCP localport=" + ports + " profile=any enable=yes", out code);
            if (code != 0) { why = "admin"; return false; }
            Netsh("advfirewall firewall add rule name=\"" + RuleUdp + "\" dir=in action=allow protocol=UDP localport=8734 profile=any enable=yes", out code);
            string exe = ExePath();
            if (exe.Length > 0) {
                Netsh("advfirewall firewall add rule name=\"" + RuleApp + "\" dir=in action=allow program=\"" + exe + "\" profile=any enable=yes", out code);
            }
            return true;
        }
        RemoveRule(rules, RuleTcp);
        RemoveRule(rules, RuleUdp);
        RemoveRule(rules, RuleApp);
        bool a = AddRule(rules, RuleTcp, ProtoTcp, Ports(port), null);
        bool b = AddRule(rules, RuleUdp, ProtoUdp, "8734", null);
        string path = ExePath();
        bool c = (path.Length == 0) ? false : AddRule(rules, RuleApp, ProtoAny, null, path);
        if (!a) { why = "admin"; return false; }
        if (!b) { why = "partial"; }
        if (!c) { why = (why.Length == 0) ? "partial" : why; }
        return a;
    }

    static string Ports(int port) {
        // the port the program listens on now, the two alternates the phone tries, and the
        // control port, so a port change does not lock the phone out
        List<string> p = new List<string>();
        p.Add(port.ToString());
        string[] more = new string[] { "8731", "8732", "8733" };
        for (int i = 0; i < more.Length; i++) { if (!p.Contains(more[i])) { p.Add(more[i]); } }
        return string.Join(",", p.ToArray());
    }

    // ---------- the elevated copy ----------

    // Runs in the copy started with "runas": writes the outcome where the first copy reads it.
    public static void AllowNow(string portArg) {
        int port = 8731;
        int.TryParse(portArg, out port);
        if (port < 1 || port > 65535) { port = 8731; }
        string why = "";
        bool ok = false;
        try { ok = AllowNow(port, out why); } catch (Exception ex) { why = ex.GetType().Name; }
        string st = "unknown";
        try { string w2; st = Status(port, out w2); } catch { }
        string json = "{\"ok\":" + (ok ? "true" : "false") + ",\"state\":\"" + st + "\",\"why\":\"" + why + "\",\"port\":" + port + "}";
        try { File.WriteAllText(ResultPath(), json, new UTF8Encoding(false)); } catch { }
    }

    // allowed | needsadmin(uac) | blocked | unknown, after one UAC prompt
    public static string Allow(int port, out string why) {
        why = "";
        string res = ResultPath();
        try { File.Delete(res); } catch { }
        string exe = ExePath();
        if (exe.Length == 0) { why = "noexe"; return "unknown"; }
        try {
            ProcessStartInfo psi = new ProcessStartInfo(exe, "--fw-allow " + port);
            psi.UseShellExecute = true;
            psi.Verb = "runas";
            psi.WindowStyle = ProcessWindowStyle.Hidden;
            Process p = Process.Start(psi);
            if (p == null) { why = "error"; return "unknown"; }
            p.WaitForExit(30000);
        } catch (System.ComponentModel.Win32Exception wex) {
            // 1223: he said no to the UAC prompt. That is not a failure of the program.
            if (wex.NativeErrorCode == 1223) { why = "uac"; return "needsadmin"; }
            why = "win32:" + wex.NativeErrorCode;
            return "unknown";
        } catch (Exception ex) {
            why = ex.GetType().Name;
            return "unknown";
        }
        string body = "";
        try { if (File.Exists(res)) { body = File.ReadAllText(res); } } catch { }
        try { File.Delete(res); } catch { }
        if (body.Length == 0) { why = "noresult"; return "unknown"; }
        string st = "unknown";
        int q = body.IndexOf("\"state\":\"");
        if (q >= 0) {
            int e = body.IndexOf('"', q + 9);
            if (e > q) { st = body.Substring(q + 9, e - (q + 9)); }
        }
        int q2 = body.IndexOf("\"why\":\"");
        if (q2 >= 0) {
            int e2 = body.IndexOf('"', q2 + 7);
            if (e2 > q2) { why = body.Substring(q2 + 7, e2 - (q2 + 7)); }
        }
        return st;
    }

    // ---------- the network profile ----------

    // Public / Private / Domain / none, and the name of the network Windows has for it.
    // A Public network is the one where Windows blocks an inbound connection without asking,
    // so the page has to know which one it is on.
    public static string NetProfile(out string name) {
        name = "";
        try {
            Type t = Type.GetTypeFromProgID("HNetCfg.NLM");
            if (t != null) {
                object nlm = Activator.CreateInstance(t);
                object nets = nlm.GetType().InvokeMember("GetNetworks", BindingFlags.InvokeMethod, null, nlm, new object[] { 1 });
                if (nets != null) {
                    object countObj = Get(nets, "Count");
                    int n = 0;
                    try { n = Convert.ToInt32(countObj); } catch { }
                    string best = "";
                    for (int i = 1; i <= n; i++) {
                        object net = null;
                        try { net = nets.GetType().InvokeMember("Item", BindingFlags.GetProperty, null, nets, new object[] { i }); } catch { }
                        if (net == null) { continue; }
                        object cat = Get(net, "Category");
                        object nm = Get(net, "Name");
                        string catName = CatName(cat);
                        if (catName.Length == 0) { continue; }
                        if (nm != null && best.Length == 0) { best = nm.ToString(); }
                        // the strictest one wins: a Public network in the list is the one that blocks
                        if (catName == "Public") { name = (nm == null) ? "" : nm.ToString(); return "Public"; }
                        best = catName;
                    }
                    if (best.Length > 0) { name = best; return best; }
                }
            }
        } catch { }
        return "unknown";
    }

    static string CatName(object cat) {
        if (cat == null) { return ""; }
        int c = -1;
        try { c = Convert.ToInt32(cat); } catch { return ""; }
        // NLM_NETWORK_CATEGORY: 0 public, 1 private, 2 domain
        if (c == 0) { return "Public"; }
        if (c == 1) { return "Private"; }
        if (c == 2) { return "Domain"; }
        return "";
    }

    // ---------- netsh ----------

    static string Netsh(string args, out int code) {
        code = -1;
        try {
            string exe = Path.Combine(Environment.SystemDirectory, "netsh.exe");
            ProcessStartInfo psi = new ProcessStartInfo(exe, args);
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            Process p = Process.Start(psi);
            if (p == null) { return ""; }
            string o = p.StandardOutput.ReadToEnd() + p.StandardError.ReadToEnd();
            p.WaitForExit(8000);
            code = p.ExitCode;
            return o;
        } catch { return ""; }
    }
}
}
