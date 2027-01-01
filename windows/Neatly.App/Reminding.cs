using System.Diagnostics;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml.Linq;
using Microsoft.Win32;
using Microsoft.Windows.AppLifecycle;
using Neatly.Core;
using Windows.Data.Xml.Dom;
using Windows.UI.Notifications;

namespace NeatlyApp;

/// <summary>What a notification or one of its buttons asks for, such as neatly:snooze/(note's id)/10.</summary>
internal sealed partial record Link(string Action, string Id, int Minutes)
{
    public const string Open = "note", Done = "done", Snooze = "snooze";
    [GeneratedRegex(@"\bneatly(?:-test)?:(note|done|snooze)/([0-9a-f-]{36})(?:/([0-9]{1,4}))?(?![0-9a-z/])")] private static partial Regex Shape();

    /// <summary>The link in a command line, if there is one. Other apps and web pages can send these too, so it takes nothing else from them.</summary>
    public static Link? In(string text) => Shape().Match(text) is { Success: true } m && SyncId.Clean(m.Groups[2].Value) is { } id
        ? new(m.Groups[1].Value, id, m.Groups[3].Success ? Math.Max(1, int.Parse(m.Groups[3].Value)) : 10) : null;
}

/// <summary>
/// Shows reminders, and has Windows start Neatly when one is due and it's closed. Windows needs to know three things:
/// whose notifications these are, what opens their links, and when to look. Nothing runs in between.
/// </summary>
internal sealed class Reminding
{
    private const string Group = "reminders";
    private readonly string _appId, _scheme, _task, _arguments;
    private readonly bool _real;
    private string? _exe;

    private Reminding(string suffix, string arguments, bool real) => (_appId, _scheme, _task, _arguments, _real) =
        ("Cubepad.Neatly" + suffix, "neatly" + suffix.ToLowerInvariant().Replace('.', '-'), "Neatly reminders" + suffix.Replace('.', ' ').ToLowerInvariant(), arguments, real);

    /// <summary>For the usual notes. Others, used with --data, only have reminders while the app is open.</summary>
    public static Reminding For(string folder)
    {
        if (folder.Equals(Program.UsualFolder, StringComparison.OrdinalIgnoreCase)) return new("", "", true);
#if DEBUG
        // To try the real thing by hand, without touching the real notes or the installed app.
        if (Path.GetFileName(folder) == "neatly-away-test") return new(".Test", $"--data \"{folder}\" ", true);
#endif
        return new(".Other", "", false);
    }

    /// <summary>When to try again if Windows wouldn't show one, rather than over and over.</summary>
    public static long Later => NoteStore.Now + 10 * 60_000;

    /// <summary>The checks listen here instead of showing notifications.</summary>
    internal static Action<string, string>? Shown { get; set; }

    // ---- What Windows knows about us ------------------------------------------------------------

    private string CommandKey => $@"Software\Classes\{_scheme}\shell\open\command";

    /// <summary>Tells Windows who we are. The installed copy always wins over one being worked on.</summary>
    private bool Register()
    {
        if (!_real) return false;
        if (_exe != null) return true;
        var mine = Environment.ProcessPath!;
        try
        {
            using (var known = Registry.CurrentUser.OpenSubKey(CommandKey))
                if (known?.GetValue(null) is string was && was.Split('"') is [_, var exe, ..] && File.Exists(exe) && !Path.GetDirectoryName(mine)!.EndsWith(@"\Programs\Neatly", StringComparison.OrdinalIgnoreCase)) _exe = exe;
            if (_exe != null) return true;
            using (var app = Registry.CurrentUser.CreateSubKey($@"Software\Classes\AppUserModelId\{_appId}"))
            {
                app.SetValue("DisplayName", "Neatly");
                app.SetValue("IconUri", Path.Combine(Path.GetDirectoryName(mine)!, "Assets", "Logo.png"));
            }
            using (var link = Registry.CurrentUser.CreateSubKey($@"Software\Classes\{_scheme}")) { link.SetValue(null, "URL:Neatly"); link.SetValue("URL Protocol", ""); }
            using (var open = Registry.CurrentUser.CreateSubKey(CommandKey)) open.SetValue(null, $"\"{mine}\" {_arguments}\"%1\"");
            _exe = mine;
            return true;
        }
        catch (Exception e) when (e is UnauthorizedAccessException or IOException or System.Security.SecurityException) { return false; }
    }

    // ---- Notifications --------------------------------------------------------------------------

    private static bool IsNotificationError(Exception e) => e is System.Runtime.InteropServices.COMException or UnauthorizedAccessException or ArgumentException or InvalidOperationException;

    /// <summary>Whether Windows lets Neatly show notifications.</summary>
    public bool Allowed
    {
        get
        {
            if (Shown != null || !Register()) return true;
            try { return ToastNotificationManager.CreateToastNotifier(_appId).Setting == NotificationSetting.Enabled; }
            catch (Exception e) when (IsNotificationError(e)) { return true; } // Windows doesn't know us until the first one.
        }
    }

    /// <summary>Text that can go in XML: no control characters or halves of emoji.</summary>
    private static string Clean(string s) => string.Concat(s.EnumerateRunes().Where(r => r.Value is '\n' or >= 32 and not (0xFFFE or 0xFFFF)).Select(r => r.ToString()));

    internal static (string Title, string Text) Words(Note note, bool show)
    {
        if (!show) return ("Reminder", "Open Neatly to see the note.");
        var lines = (note.IsChecklist ? note.Items.Where(i => !i.Checked && !string.IsNullOrWhiteSpace(i.Text)).Select(i => "\u25CB " + i.Text.Trim()) : RichText.Strip(note.Content).ReplaceLineEndings("\n").Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0)).ToList();
        var title = note.Title.Trim();
        if (title.Length == 0 && !note.IsChecklist && lines.Count > 0) { title = lines[0]; lines.RemoveAt(0); }
        if (note.IsChecklist && lines.Count == 0) lines.Add("Everything's ticked off");
        static string Cut(string s, int most) => s.Length <= most ? s : string.Concat(s.AsSpan(0, most), "\u2026");
        return (Clean(Cut(title.Length > 0 ? title.ReplaceLineEndings(" ") : "Reminder", 120)), Clean(Cut(string.Join('\n', lines.Take(4)), 300)));
    }

    /// <summary>It stays on screen until the person does something with it. False if it couldn't be shown.</summary>
    public bool Show(DueReminder due, bool words)
    {
        var (title, text) = Words(due.Note, words);
        if (Shown != null) { Shown(title, text); return true; }
        if (!_real) return true;
        if (!Register()) return false;
        string To(string action) => $"{_scheme}:{action}/{due.Note.Id}";
        static XElement Button(string name, string to) => new("action", new XAttribute("content", name), new XAttribute("activationType", "protocol"), new XAttribute("arguments", to));
        var says = new XElement("binding", new XAttribute("template", "ToastGeneric"), new XElement("text", title));
        if (text.Length > 0) says.Add(new XElement("text", text));
        if (due.Note.Repeat != Repeats.None) says.Add(new XElement("text", new XAttribute("placement", "attribution"), Repeats.Name(due.Note.Repeat)));
        var toast = new XElement("toast", new XAttribute("scenario", "reminder"), new XAttribute("activationType", "protocol"), new XAttribute("launch", To(Link.Open)),
            new XAttribute("displayTimestamp", DateTimeOffset.FromUnixTimeMilliseconds(due.At).ToString("yyyy-MM-ddTHH:mm:ssZ")), new XElement("visual", says),
            new XElement("actions", Button("Snooze 10 min", To(Link.Snooze) + "/10"), Button("1 hour", To(Link.Snooze) + "/60"), Button("Done", To(Link.Done))));
        try
        {
            var xml = new XmlDocument();
            xml.LoadXml(toast.ToString(SaveOptions.DisableFormatting));
            ToastNotificationManager.CreateToastNotifier(_appId).Show(new ToastNotification(xml) { Tag = due.Note.Id, Group = Group });
            return true;
        }
        catch (Exception e) when (IsNotificationError(e)) { return false; }
    }

    /// <summary>Takes away notifications that have been dealt with, here or on another device.</summary>
    public void Tidy(NoteStore store)
    {
        if (Shown != null || !Register()) return; // One may have been shown while Neatly was closed.
        try
        {
            var history = ToastNotificationManager.History;
            foreach (var toast in history.GetHistory(_appId).ToList())
                if (store.NoteById(toast.Tag) is not { IsTrashed: false, ReminderAt: { } at } note || note.Repeat == Repeats.None && at > NoteStore.Now) history.Remove(toast.Tag, Group, _appId);
        }
        catch (Exception e) when (IsNotificationError(e)) { /* It can stay. */ }
    }

    // ---- Being started when one is due ----------------------------------------------------------

    /// <summary>
    /// Has Windows start Neatly at <paramref name="next"/>, and when the person signs in or unlocks the PC, in case it was off or
    /// asleep then. With null, not at all. This takes a moment, so keep it off the window's thread.
    /// </summary>
    public void WakeAt(long? next)
    {
        if (Shown != null || !Register()) return;
        if (next == null) { Tasks("/Delete", "/F"); return; }
        var me = System.Security.Principal.WindowsIdentity.GetCurrent().User!.Value;
        var at = DateTimeOffset.FromUnixTimeMilliseconds(Math.Max(next.Value, NoteStore.Now + 5000)).AddMilliseconds(999);
        XNamespace ns = "http://schemas.microsoft.com/windows/2004/02/mit/task";
        XElement E(string name, params object[] inside) => new(ns + name, inside);
        var task = E("Task", new XAttribute("version", "1.2"),
            E("RegistrationInfo", E("Description", "Shows a reminder from Neatly when it's due and Neatly is closed. Neatly removes this when there are no more reminders.")),
            E("Triggers",
                E("TimeTrigger", E("StartBoundary", at.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ssZ"))),
                E("LogonTrigger", E("UserId", me)),
                E("SessionStateChangeTrigger", E("StateChange", "SessionUnlock"), E("UserId", me))),
            E("Principals", E("Principal", new XAttribute("id", "me"), E("UserId", me), E("LogonType", "InteractiveToken"), E("RunLevel", "LeastPrivilege"))),
            E("Settings", E("MultipleInstancesPolicy", "Queue"), E("DisallowStartIfOnBatteries", "false"), E("StopIfGoingOnBatteries", "false"), E("StartWhenAvailable", "true"), E("ExecutionTimeLimit", "PT5M"), E("Priority", "5")),
            E("Actions", new XAttribute("Context", "me"), E("Exec", E("Command", _exe!), E("Arguments", _arguments + "--remind"))));
        var file = Path.Combine(Path.GetTempPath(), $"neatly-{Guid.NewGuid()}.xml");
        try
        {
            File.WriteAllText(file, "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n" + task, Encoding.Unicode);
            Tasks("/Create", "/XML", file, "/F");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* It's tried again next time. */ }
        finally { try { File.Delete(file); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { } }
    }

    private void Tasks(string what, params string[] rest)
    {
        var start = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "schtasks.exe"), [what, "/TN", _task, .. rest]) { CreateNoWindow = true, UseShellExecute = false };
        try { using var p = Process.Start(start); p?.WaitForExit(10_000); }
        catch (System.ComponentModel.Win32Exception) { /* It's been turned off on this PC. Reminders still work while Neatly is open. */ }
    }

    // ---- Sharing the notes with a copy that has no window -----------------------------------------

    private static string MakeWay(string folder) => @"Local\Neatly-" + Program.KeyOf(folder);

    /// <summary>Opens the notes. If Neatly is only showing a reminder, this asks it to finish and waits for that.</summary>
    public static NoteStore OpenStore(string folder)
    {
        for (var until = Environment.TickCount64 + 12_000; ;)
        {
            try { return NoteStore.Open(folder, new WindowsKeyProtector()); }
            catch (StoreException e) when (e.InUse && Environment.TickCount64 < until && EventWaitHandle.TryOpenExisting(MakeWay(folder), out var busy))
            {
                using (busy) busy.Set();
                Thread.Sleep(100);
            }
        }
    }

    /// <summary>Cancelled when the app's window wants the notes. Keep it until they're closed.</summary>
    internal sealed class Visit : IDisposable
    {
        private readonly EventWaitHandle _wanted;
        private readonly CancellationTokenSource _stop = new();
        private readonly RegisteredWaitHandle _wait;
        public CancellationToken Wanted => _stop.Token;
        public Visit(string folder)
        {
            _wanted = new(false, EventResetMode.ManualReset, MakeWay(folder));
            _wait = ThreadPool.RegisterWaitForSingleObject(_wanted, (_, _) => _stop.Cancel(), null, Timeout.Infinite, true);
        }
        public void Dispose() { _wait.Unregister(null); _wanted.Dispose(); }
    }
}

/// <summary>What Neatly does without a window: shows what's due, or does what a notification's button says.</summary>
internal static class Away
{
    public static void Run(string folder, Link? link)
    {
        if (AppInstance.GetInstances().FirstOrDefault(i => i.Key == Program.KeyOf(folder) && !i.IsCurrent) is { } open)
        {
            // It's open, and shows reminders itself.
            if (link != null) Task.Run(async () => await open.RedirectActivationToAsync(AppInstance.GetCurrent().GetActivatedEventArgs())).Wait(10_000);
            return;
        }
        if (!File.Exists(Path.Combine(folder, "notes.db"))) return;
        using var visit = new Reminding.Visit(folder);
        if (Open(folder) is not { } store) return;
        using (store)
        {
            try { Work(store, new Preferences(folder), Reminding.For(folder), link, visit.Wanted); }
            catch (Exception e) when (MainWindow.IsStorageError(e)) { /* What wasn't shown is still due, so it's tried again. */ }
        }
    }

    /// <summary>Another copy may be just finishing. If the notes stay in use, that one looks after the reminders.</summary>
    private static NoteStore? Open(string folder)
    {
        for (var tries = 0; ; tries++)
        {
            try { return NoteStore.Open(folder, new WindowsKeyProtector()); }
            catch (StoreException e) when (e.InUse && tries < 50) { Thread.Sleep(100); }
            catch (Exception e) when (MainWindow.IsStorageError(e)) { return null; }
        }
    }

    internal static void Work(NoteStore store, Preferences prefs, Reminding reminding, Link? link, CancellationToken wanted)
    {
        if (link != null && store.NoteById(link.Id) is { } note) Do(store, note, link);
        // Another device may have finished or moved a reminder since Neatly was last open here.
        SyncRunner.Once(store, prefs, TimeSpan.FromSeconds(8), wanted);
        if (wanted.IsCancellationRequested) return; // The window takes it from here.
        var words = new Settings(prefs).RemindersShowText;
        var refused = false;
        foreach (var due in store.DueReminders()) if (reminding.Show(due, words && !store.IsLocked(due.Note))) store.WentOff(due.Note); else refused = true;
        reminding.Tidy(store);
        reminding.WakeAt(refused ? Reminding.Later : store.NextReminder);
    }

    internal static void Do(NoteStore store, Note note, Link link)
    {
        if (link.Action == Link.Done) store.FinishReminder(note);
        else if (link.Action == Link.Snooze) store.SnoozeReminder(note, NoteStore.Now + link.Minutes * 60_000L);
    }
}
