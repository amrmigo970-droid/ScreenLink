using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace ScreenLink {

static class Program {
    public const string Ver = "3.3.5";
    public static string BaseDir = "";
    public static string AppDir = "";
    public static Srv Server = null;
    public static Form MainForm = null;
    public static NotifyIcon Tray = null;

    static Mutex mutex = null;
    static EventWaitHandle showEvent = null;
    // set by the window: how another copy of the program asks this one to come to the front
    public static Action ShowMain = null;
    public static string UpdateUrl = "";
    public static Action MinMain = null;
    public static Action MaxMain = null;
    public static Action CloseMain = null;
    static bool quitting = false;

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool SetDllDirectory(string lpPathName);

    [DllImport("user32.dll")]
    static extern bool SetForegroundWindow(IntPtr hWnd);

    [STAThread]
    static void Main(string[] args) {
        // The elevated copy: it exists only to write the firewall rules and then it is gone.
        // It runs before the single-instance check on purpose, because the running program
        // holds that mutex and this copy must not be mistaken for a second start.
        for (int i = 0; i < args.Length; i++) {
            if (args[i] == "--fw-allow") {
                string portArg = (i + 1 < args.Length) ? args[i + 1] : "8731";
                Firewall.AllowNow(portArg);
                return;
            }
        }

        bool first = false;
        try {
            mutex = new Mutex(true, "ScreenLink.App.1", out first);
        } catch { first = true; }
        if (!first) {
            // the program is already running: ask that copy to come to the front instead of
            // starting a second one and leaving him with nothing on screen
            try {
                EventWaitHandle ev = EventWaitHandle.OpenExisting("ScreenLink.Show.1");
                ev.Set();
                ev.Close();
            } catch { }
            return;
        }
        try { showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, "ScreenLink.Show.1"); } catch { }

        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);

        BaseDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ScreenLink");
        AppDir = Path.Combine(BaseDir, "app");
        try { Directory.CreateDirectory(AppDir); } catch { }

        Extract();

        try { SetDllDirectory(AppDir); } catch { }
        AppDomain.CurrentDomain.AssemblyResolve += delegate(object s, ResolveEventArgs e) {
            try {
                string name = new AssemblyName(e.Name).Name + ".dll";
                string p = Path.Combine(AppDir, name);
                if (File.Exists(p)) { return Assembly.LoadFrom(p); }
            } catch { }
            return null;
        };

        bool startHidden = false;
        for (int i = 0; i < args.Length; i++) { if (args[i] == "--tray") { startHidden = true; } }

        if (!Boot()) { return; }

        MainForm = new Shell(startHidden);
        if (showEvent != null) {
            Thread wt = new Thread(delegate() {
                while (true) {
                    try { showEvent.WaitOne(); } catch { }
                    try {
                        Action a = ShowMain;
                        if (a != null && MainForm != null && MainForm.IsHandleCreated) { MainForm.BeginInvoke(a); }
                    } catch { }
                }
            });
            wt.IsBackground = true;
            wt.Start();
        }
        Application.Run(MainForm);
    }

    // ---------- payload ----------

    static void Extract() {
        Assembly a = Assembly.GetExecutingAssembly();
        string[] names = a.GetManifestResourceNames();
        for (int i = 0; i < names.Length; i++) {
            string n = names[i];
            string file = n;
            int dot = n.LastIndexOf('.');
            if (n.StartsWith("res.")) { file = n.Substring(4); }
            string dest = Path.Combine(AppDir, file);
            // always overwrite: the pages live in a folder that survives upgrades, so
            // skipping an existing file means every later page fix silently never ships
            try {
                using (Stream s = a.GetManifestResourceStream(n)) {
                    if (s == null) { continue; }
                    using (FileStream f = File.Create(dest)) { s.CopyTo(f); }
                }
            } catch { }
        }
    }

    // ---------- boot ----------

    // the icon is a real setting: the colour picked in the settings is the one Windows shows
    // on the window and in the tray, and it is loaded again from the saved state at startup
    // FOLDERID_Downloads: the folder Explorer opens for Downloads, wherever Windows put it
    [System.Runtime.InteropServices.DllImport("shell32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
    static extern int SHGetKnownFolderPath(ref Guid id, uint flags, IntPtr token, out IntPtr path);

    public static string KnownDownloads() {
        IntPtr p = IntPtr.Zero;
        try {
            Guid g = new Guid("374DE290-123F-4565-9164-39C4925E467B");
            int hr = SHGetKnownFolderPath(ref g, 0, IntPtr.Zero, out p);
            if (hr != 0 || p == IntPtr.Zero) { return ""; }
            string v = System.Runtime.InteropServices.Marshal.PtrToStringUni(p);
            return (v == null) ? "" : v.Trim();
        } catch { return ""; }
        finally { if (p != IntPtr.Zero) { try { System.Runtime.InteropServices.Marshal.FreeCoTaskMem(p); } catch { } } }
    }

    public static void ApplyIcon() {
        string acc = (Server != null) ? Server.Acc : "amber";
        Icon ic = AppIconWin.Load(acc);
        if (ic == null) { return; }
        try { if (MainForm != null) { MainForm.Icon = ic; } } catch { }
        try { if (Program.Tray != null) { Program.Tray.Icon = ic; } } catch { }
    }

    static bool Boot() {
        Server = new Srv();
        Server.Root = AppDir;
        Server.Version = Ver;
        Server.StatePath = Path.Combine(BaseDir, "state.json");
        string profile = "";
        try { profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile); } catch { }
        // the real Downloads folder, asked of Windows: OneDrive moves it, and a path
        // guessed from the profile then points at a folder nobody opens
        string dlDir = KnownDownloads();
        if (dlDir.Length == 0) { dlDir = Path.Combine(profile, "Downloads"); }
        Server.ShareDir = Path.Combine(dlDir, "ScreenLink");

        Server.LoadState();
        // a build before this one guessed %USERPROFILE%\Downloads. If that is what is
        // saved, move to the folder Windows actually uses so a sent file is where he looks.
        try {
            string guessed = Path.Combine(profile, "Downloads", "ScreenLink");
            string saved = (Server.ShareDir == null) ? "" : Server.ShareDir;
            if (saved.Length == 0 || string.Equals(saved.TrimEnd('\\'), guessed.TrimEnd('\\'), StringComparison.OrdinalIgnoreCase)) {
                if (!string.Equals(Server.ShareDir, Path.Combine(dlDir, "ScreenLink"), StringComparison.OrdinalIgnoreCase)) {
                    Server.ShareDir = Path.Combine(dlDir, "ScreenLink");
                    try { Server.SaveState(); } catch { }
                }
            }
        } catch { }
        try { Directory.CreateDirectory(Server.ShareDir); } catch { }
        // the Run key is the truth about starting with Windows: the tray menu has always
        // written it, so a saved flag that disagreed with it would be a lie in the settings
        try { Server.Auto = AutoStartOn(); } catch { }
        try { CaptureService.SetMonitor(Server.MonPref); } catch { }
        try { CaptureService.SetQuality(QWidth(Server.Qual), QLevel(Server.Qual)); } catch { }
        Server.OnQuit = delegate {
            try {
                if (MainForm != null && MainForm.IsHandleCreated) {
                    MainForm.BeginInvoke((MethodInvoker)delegate { Program.Shutdown(); });
                } else { Program.Shutdown(); }
            } catch { try { Application.Exit(); } catch { } }
        };
        Server.OnSettingsChange = delegate {
            try { CaptureService.SetMonitor(Server.MonPref); } catch { }
            try { CaptureService.SetQuality(QWidth(Server.Qual), QLevel(Server.Qual)); } catch { }
            try { SetAutoStart(Server.Auto, Server.Hidden); } catch { }
            ApplyIcon();
        };
        Server.DetectLan();
        if (!Server.Start(Server.PortPref >= 1024 ? Server.PortPref : 8731)) {
            MessageBox.Show(Lang.T("مش قادر أفتح البورت. اقفل أي نسخة تانية من البرنامج وجرب تاني.",
                                   "ScreenLink could not open a port. Close any other copy of the program and try again."),
                "ScreenLink", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return false;
        }
        Server.RefreshUrl();

        try { CaptureService.LogPath = Path.Combine(BaseDir, "screenlink.log"); } catch { }
        Server.Log = CaptureService.LogLine;
        // control, gate and audio lines go to the same file: screenlink.log beside the exe
        try { CtlLog.Sink = CaptureService.LogLine; } catch { }
        try { CaptureService.LogLine("ScreenLink " + Ver + " starting"); } catch { }
        try { CaptureService.MakeDpiAware(); } catch { }
        try { CaptureService.Start(); } catch { }
        // each of these can fail because another program holds the port. A failure used
        // to be swallowed, so taps, discovery or the phone mirror just never worked.
        Lang.Code = Server.LangCode;
        Server.OnLangChange = delegate { Lang.Code = Server.LangCode; if (MainForm != null) { try { ((Shell)MainForm).RebuildTray(); } catch { } } };
        try { Server.CtlUp = CtlCast.Start(8733, Server.Token); } catch { Server.CtlUp = false; }
        if (!Server.CtlUp) { try { CaptureService.LogLine("control port 8733 is busy: taps, keys and the volume buttons will not work"); } catch { } }
        try { PhoneCast.SetCode(Server.Token); PhoneCast.Start(8732); } catch { }
        try { ClipWatch.Start(); } catch { }
        try {
            Server.BeaconUp = Beacon.Start(8734, Environment.MachineName, Server.Port);
            Beacon.SetCode(Server.Token);
        } catch { Server.BeaconUp = false; }
        if (!Server.BeaconUp) { try { CaptureService.LogLine("discovery beacon 8734 could not start: the phone has to be given the address by hand"); } catch { } }
        return true;
    }

    public static void Shutdown() {
        if (quitting) { return; }
        quitting = true;
        try { Beacon.Stop(); } catch { }
        try { Server.Stop(); } catch { }
        try { if (Tray != null) { Tray.Visible = false; Tray.Dispose(); } } catch { }
        Application.Exit();
    }

    // the three quality presets, in the same numbers the page offers
    public static int QWidth(string q) {
        if (q == "high") { return 1280; }
        if (q == "low") { return 640; }
        return 960;
    }
    public static int QLevel(string q) {
        if (q == "high") { return 60; }
        if (q == "low") { return 45; }
        return 50;
    }

    // ---------- autostart ----------

    public static bool AutoStartOn() {
        try {
            using (Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(
                "Software\\Microsoft\\Windows\\CurrentVersion\\Run", false)) {
                if (k == null) { return false; }
                string v = k.GetValue("ScreenLink") as string;
                return !string.IsNullOrEmpty(v);
            }
        } catch { return false; }
    }

    public static bool SetAutoStart(bool on) { return SetAutoStart(on, false); }

    public static bool SetAutoStart(bool on, bool hidden) {
        try {
            using (Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(
                "Software\\Microsoft\\Windows\\CurrentVersion\\Run", true)) {
                if (k == null) { return false; }
                if (on) { k.SetValue("ScreenLink", "\"" + Application.ExecutablePath + "\"" + (hidden ? " --tray" : "")); }
                else { k.DeleteValue("ScreenLink", false); }
                return true;
            }
        } catch { return false; }
    }
}

public class Shell : Form {
    WebView2 web = null;
    bool hidden = false;
    bool reallyClose = false;

    public Shell(bool startHidden) {
        hidden = startHidden;
        Text = "ScreenLink " + Program.Ver;
        Width = 1280;
        Height = 860;
        MinimumSize = new Size(760, 520);
        StartPosition = FormStartPosition.CenterScreen;
        BackColor = Color.FromArgb(16, 19, 23);
        try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
        Program.ApplyIcon();
        if (startHidden) { ShowInTaskbar = false; Opacity = 0; }

        BuildTray();
        BuildWeb();

        Shown += delegate(object s, EventArgs e) {
            if (hidden) { Hide(); ShowInTaskbar = false; Opacity = 1; }
        };
        // X, the close button and Alt+F4 all mean the same thing now: quit. Hiding the
        // window is a separate, named thing in the tray, so nothing happens behind his back.
        FormClosing += delegate(object s, FormClosingEventArgs e) {
            if (e.CloseReason == CloseReason.UserClosing) { reallyClose = true; }
        };
        FormClosed += delegate {
            if (reallyClose) { Program.Shutdown(); }
        };
        Program.ShowMain = delegate { ShowWindow(); };
        Program.MinMain = delegate { WindowState = FormWindowState.Minimized; };
        Program.MaxMain = delegate {
            WindowState = (WindowState == FormWindowState.Maximized) ? FormWindowState.Normal : FormWindowState.Maximized;
        };
        Program.CloseMain = delegate { Close(); };
    }

    // ---------- web ----------

    void BuildWeb() {
        try {
            web = new WebView2();
            web.Dock = DockStyle.Fill;
            Controls.Add(web);
            web.CoreWebView2InitializationCompleted += delegate(object s, CoreWebView2InitializationCompletedEventArgs e) {
                if (e != null && e.IsSuccess) {
                    try { web.CoreWebView2.Navigate(LocalUrl()); } catch { }
                } else {
                    ShowFallback(Lang.T("البرنامج محتاج Microsoft Edge WebView2 Runtime عشان يعرض واجهته. نزّله من مايكروسوفت (مجاني) وشغّل البرنامج تاني.", "The program needs the Microsoft Edge WebView2 Runtime to show its window. Install it from Microsoft (free) and start the program again."));
                }
            };
            web.EnsureCoreWebView2Async(null);
        } catch {
            ShowFallback(Lang.T("البرنامج محتاج Microsoft Edge WebView2 Runtime عشان يعرض واجهته. نزّله من مايكروسوفت (مجاني) وشغّل البرنامج تاني.", "The program needs the Microsoft Edge WebView2 Runtime to show its window. Install it from Microsoft (free) and start the program again."));
        }
    }

    public static string LocalUrl() {
        int p = (Program.Server == null) ? 8731 : Program.Server.Port;
        return "http://127.0.0.1:" + p + "/";
    }

    void ShowFallback(string why) {
        try {
            if (web != null) { Controls.Remove(web); web.Dispose(); web = null; }
        } catch { }
        Panel p = new Panel();
        p.Dock = DockStyle.Fill;
        p.BackColor = Color.FromArgb(16, 19, 23);
        Label l = new Label();
        l.ForeColor = Color.FromArgb(231, 233, 236);
        l.Font = new Font("Segoe UI", 12f);
        l.AutoSize = false;
        l.Dock = DockStyle.Top;
        l.Height = 150;
        l.Padding = new Padding(24, 24, 24, 0);
        string code = (Program.Server == null) ? "" : Program.Server.Token;
        string url = (Program.Server == null) ? "" : Program.Server.LanUrl;
        l.Text = why + "\r\n\r\n" +
                 Lang.T("البرنامج لسه شغال، والتليفون يقدر يتوصل.", "The program is still running, and the phone can still connect.") + "\r\n" +
                 Lang.T("العنوان: ", "Address: ") + url + "\r\n" + Lang.T("الكود: ", "Code: ") + code;
        Button b1 = new Button();
        b1.Text = Lang.T("افتح في المتصفح", "Open in the browser");
        b1.Width = 190;
        b1.Height = 38;
        b1.Left = 24;
        b1.Top = 165;
        b1.Click += delegate { try { System.Diagnostics.Process.Start(LocalUrl()); } catch { } };
        Button b2 = new Button();
        b2.Text = Lang.T("ثبّت محرك العرض", "Install the web runtime");
        b2.Width = 210;
        b2.Height = 38;
        b2.Left = 226;
        b2.Top = 165;
        b2.Click += delegate {
            try { System.Diagnostics.Process.Start("https://go.microsoft.com/fwlink/p/?LinkId=2124703"); } catch { }
        };
        p.Controls.Add(b2);
        p.Controls.Add(b1);
        p.Controls.Add(l);
        Controls.Add(p);
    }

    // ---------- tray ----------

    void BuildTray() {
        ContextMenuStrip m = new ContextMenuStrip();
        ToolStripMenuItem open = new ToolStripMenuItem(Lang.T("افتح ScreenLink", "Open ScreenLink"));
        open.Click += delegate { ShowWindow(); };
        ToolStripMenuItem copy = new ToolStripMenuItem(Lang.T("انسخ عنوان التليفون", "Copy the phone address"));
        copy.Click += delegate {
            try { Clipboard.SetText(Program.Server.LanUrl); } catch { }
        };
        ToolStripMenuItem folder = new ToolStripMenuItem(Lang.T("افتح مجلد الملفات", "Open the shared folder"));
        folder.Click += delegate {
            try { System.Diagnostics.Process.Start(Program.Server.ShareDir); } catch { }
        };
        ToolStripMenuItem auto = new ToolStripMenuItem(Lang.T("يبدأ مع ويندوز", "Start with Windows"));
        auto.CheckOnClick = true;
        auto.Checked = Program.AutoStartOn();
        auto.Click += delegate(object s, EventArgs e) {
            bool want = ((ToolStripMenuItem)s).Checked;
            bool keepHidden = false;
            try { keepHidden = Program.Server.Hidden; } catch { }
            if (!Program.SetAutoStart(want, keepHidden)) {
                ((ToolStripMenuItem)s).Checked = !want;
                MessageBox.Show(Lang.T("مش قادر أغيّر إعداد البدء مع ويندوز.", "Could not change the startup setting."), "ScreenLink");
            } else {
                // keep the settings surface in step with the menu he just used
                try { Program.Server.Auto = want; } catch { }
            }
        };
        ToolStripMenuItem toTray = new ToolStripMenuItem(Lang.T("تصغير للترايّ", "Minimize to the tray"));
        toTray.Click += delegate { HideToTray(); };
        ToolStripMenuItem quit = new ToolStripMenuItem(Lang.T("إغلاق", "Quit"));
        quit.Click += delegate { reallyClose = true; Program.Shutdown(); };
        m.Items.Add(open);
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add(copy);
        m.Items.Add(folder);
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add(toTray);
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add(auto);
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add(quit);

        Program.Tray = new NotifyIcon();
        // the exe carries the real icon now, so take it from there; the png beside it is
        // the fallback for a copy that lost its icon resource
        try { Icon own = Icon.ExtractAssociatedIcon(Application.ExecutablePath); if (own != null) { Program.Tray.Icon = own; } } catch { }
        if (Program.Tray.Icon == null) {
            try {
                string ico = Path.Combine(Program.AppDir, "icon.png");
                if (File.Exists(ico)) { Program.Tray.Icon = new Icon(Icon.FromHandle(new Bitmap(ico).GetHicon()), 16, 16); }
            } catch { }
        }
        if (Program.Tray.Icon == null) { try { Program.Tray.Icon = SystemIcons.Application; } catch { } }
        Program.ApplyIcon();
        Program.Tray.Text = "ScreenLink " + Program.Ver;
        Program.Tray.Visible = true;
        Program.Tray.ContextMenuStrip = m;
        Program.Tray.DoubleClick += delegate { ShowWindow(); };
        Program.Tray.BalloonTipClicked += delegate { ShowWindow(); };
    }

    public void RebuildTray() {
        try {
            if (Program.Tray != null) { Program.Tray.Visible = false; Program.Tray.Dispose(); }
        } catch { }
        BuildTray();
    }

    bool trayHintShown = false;

    // the only way the window goes away without quitting: the tray item, said out loud
    public void HideToTray() {
        try {
            Hide();
            ShowInTaskbar = false;
            if (!trayHintShown) {
                trayHintShown = true;
                try {
                    Program.Tray.BalloonTipTitle = "ScreenLink";
                    Program.Tray.BalloonTipText = Lang.T("لسه شغال — دوس هنا للخروج", "Still running - click here to quit");
                    Program.Tray.BalloonTipIcon = ToolTipIcon.Info;
                    Program.Tray.ShowBalloonTip(6000);
                } catch { }
            }
        } catch { }
    }

    [DllImport("user32.dll")]
    static extern bool SetForegroundWindow(IntPtr hWnd);

    public void ShowWindow() {
        try {
            ShowInTaskbar = true;
            if (!Visible) { Show(); }
            WindowState = FormWindowState.Normal;
            BringToFront();
            Activate();
            // a second launch is the user asking for this window: put it in front
            try { SetForegroundWindow(Handle); } catch { }
            try { TopMost = true; TopMost = false; } catch { }
            if (web != null && web.CoreWebView2 != null) { web.CoreWebView2.Navigate(LocalUrl()); }
        } catch { }
    }
}
}
