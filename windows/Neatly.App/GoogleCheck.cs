#if DEBUG
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Neatly.Core;
using Neatly.Core.Sync;
using Neatly.Core.Tests;

namespace NeatlyApp;

/// <summary>
/// Signing in with Google and syncing through it in the real window, with a pretend Google and a pretend
/// second device: Neatly.exe --check google report.txt. Pictures of the window are saved beside the report.
/// </summary>
internal static class GoogleCheck
{
    private const string Password = "correct horse battery";

    public static async Task Run(Action<MainWindow> opened, string report)
    {
        using var log = new StreamWriter(report) { AutoFlush = true }; var failed = 0;
        void Check(string name, object? expected, object? actual)
        {
            var ok = Equals(expected, actual);
            if (!ok) failed++;
            log.WriteLine($"{(ok ? "ok  " : "FAIL")} {name}{(ok ? "" : $"\n       expected {expected}\n       actual   {actual}")}");
        }
        async Task<bool> Until(Func<bool> done, double seconds = 15)
        {
            for (var end = DateTime.Now.AddSeconds(seconds); !done() && DateTime.Now < end;) await Task.Delay(50);
            return done();
        }
        var root = Path.Combine(Path.GetTempPath(), "neatly-check-" + Guid.NewGuid());
        var mine = Path.Combine(root, "mine");
        var shots = Path.GetDirectoryName(Path.GetFullPath(report))!;
        var drive = new FakeDrive();
        using var http = new HttpClient(drive);
        (Google.Http, Google.Client) = (http, new("client", "secret"));
        var pages = 0; var answers = true;
        Google.OpenBrowser = page => { pages++; if (answers) _ = drive.Browser(page); };

        MainWindow.AnyWeb ??= new Pictures.PretendWeb([]); // Nothing here should open real pages.
        var keep = new MainWindow(Path.Combine(root, "keep")); keep.Activate(); // The app ends with its last window.
        MainWindow Start() { var w = new MainWindow(mine); opened(w); w.Activate(); return w; }
        async Task Shot(UIElement what, string name) { await Task.Delay(400); await Pictures.Take(what, Path.Combine(shots, name + ".png")); }
        void Press(MainWindow w, string name) => ((IInvokeProvider)new ButtonAutomationPeer(SyncCheck.All<Button>(SyncCheck.Popup(w)!).First(b => b.Name == name))).Invoke();
        // The dialog in front once it has this in it.
        async Task<UIElement> Dialog<T>(MainWindow w) where T : DependencyObject { await Until(() => SyncCheck.Popup(w) is { } p && SyncCheck.All<T>(p).Any()); await Task.Delay(300); return SyncCheck.Popup(w)!; }
        async Task Again(MainWindow w) { await Until(() => !w.Syncing.Running); await w.Syncing.Run(); await Task.Delay(100); await w.Syncing.Run(); }
        NoteStore? other = null;
        try
        {
            var window = Start(); var page = window.SyncView;
            await Until(() => ((FrameworkElement)window.Content).IsLoaded); await Task.Delay(300);
            window.New(false); window.NoteTitle.Text = "From this PC"; await Until(() => window.OpenNote?.Title == "From this PC", 5); window.SaveNow(); // Windows says later that it was typed.
            window.ShowSync(true); await Shot(window.Content, "google-off");

            // ---- Signing in ----
            answers = false;
            var start = page.StartWithGoogle();
            await Shot(await Dialog<ProgressRing>(window), "google-waiting");
            Press(window, "SecondaryButton"); await Until(() => pages == 2, 5);
            Check("the page can be opened again", 2, pages);
            Press(window, "CloseButton"); await start;
            Check("cancelling changes nothing", (false, 0), (window.Syncing.On, drive.Files.Count));

            answers = true; start = page.StartWithGoogle();
            var ask = await Dialog<PasswordBox>(window); if (ask == null) { log.WriteLine($"     said: {window.Said}; {start.Status}; {string.Join(", ", drive.Requests)}"); throw new InvalidOperationException("No password dialog"); }
            await Shot(ask, "google-password");
            foreach (var box in SyncCheck.All<PasswordBox>(ask)) box.Password = Password;
            await Task.Delay(200); Press(window, "PrimaryButton"); await start;
            Check("signing in and making a password turns sync on", (true, true, "sam@example.com"), (window.Syncing.On, window.Syncing.UsesGoogle, window.Syncing.Place));
            Check("and it syncs by itself", true, await Until(() => window.Syncing.LastAt != null));
            Check("the sign-in isn't kept in plain text", false, File.ReadAllText(Path.Combine(mine, "preferences.json")).Contains("refresh\""));

            // ---- Another device ----
            other = NoteStore.Open(Path.Combine(root, "theirs"), new WindowsKeyProtector());
            var files = new DriveFolder(http, new GoogleAccount(http, new("client", "secret"), "refresh").Token);
            var syncer = await Task.Run(() => Syncer.TurnOn(other, files, Syncer.OpenKey(files, Password)!, "Pixel phone", "1.0"));
            syncer.Sync();
            Check("the note reaches it", "From this PC", other.Notes.Single().Title);
            var there = other.Notes.Single(); var was = NoteStore.Snapshot(there); there.Content = "Typed on the phone"; other.Close(there, was); syncer.Sync();
            Check("a change there arrives here by itself", true, await Until(() => window.Notes.Notes.Single().Content == "Typed on the phone", 45));
            await Until(() => window.Syncing.Report?.Devices.Count == 1); await Shot(window.Content, "google-on");
            ((FrameworkElement)window.Content).RequestedTheme = ElementTheme.Dark; await Shot(window.Content, "google-dark");
            ((FrameworkElement)window.Content).RequestedTheme = ElementTheme.Default;

            // ---- Things going wrong ----
            drive.Offline = true; await Again(window);
            Check("being offline isn't a problem to fix", (true, true, (SyncProblem?)null), (window.Syncing.Failed, window.Syncing.Offline, window.Syncing.Problem)); await Shot(window.Content, "google-offline");
            drive.Offline = false; await Again(window);
            Check("and it carries on after", (false, false), (window.Syncing.Failed, window.Syncing.Offline));

            window.Open(window.Notes.Notes.Single()); window.NoteTitle.Text = "Written while full"; window.ShowSync(true);
            drive.Instead = r => r.RequestUri!.AbsolutePath.StartsWith("/upload") ? FakeDrive.Refuse(403, "storageQuotaExceeded") : null; await Again(window);
            Check("full storage says so", SyncProblem.StorageFull, window.Syncing.Problem); await Shot(window.Content, "google-full");
            drive.Instead = null; await Again(window); syncer.Sync();
            Check("and the change goes once there's room", ((SyncProblem?)null, "Written while full"), (window.Syncing.Problem, there.Title));

            (drive.SignedOut, drive.Access) = (true, "access-2"); await Again(window);
            Check("being signed out says so", SyncProblem.SignedOut, window.Syncing.Problem); await Shot(window.Content, "google-signed-out");
            drive.Email = "someone.else@example.com"; await page.SignInAgain();
            Check("a different account is refused", ((SyncProblem?)SyncProblem.SignedOut, "sam@example.com"), (window.Syncing.Problem, window.Syncing.Place));
            Check("and it says which one to use", true, window.Said?.Contains("Sign in as sam@example.com"));
            drive.Email = "sam@example.com"; await page.SignInAgain();
            Check("the right one carries on", (SyncProblem?)null, window.Syncing.Problem);
            Check("Google was asked to suggest it", "sam@example.com", drive.Asked.GetValueOrDefault("login_hint"));

            // ---- Closing and opening ----
            window.ShowSync(false); window.Open(window.Notes.Notes.Single()); window.NoteTitle.Text = "Closed straight away"; await Task.Delay(30); window.RequestClose();
            syncer.Sync();
            Check("closing the app sends the last change", "Closed straight away", there.Title);
            var asked = pages; window = Start(); page = window.SyncView;
            Check("opening it again carries on, still signed in", true, await Until(() => window.Syncing.Report != null));
            Check("without asking", asked, pages);

            await window.Syncing.TurnOff();
            Check("sync turns off and keeps the notes", (false, 1), (window.Syncing.On, window.Notes.Notes.Count));
            Check("the account is forgotten here", false, File.ReadAllText(Path.Combine(mine, "preferences.json")).Contains("syncGoogle"));
            Check("and the files stay for the other device", 2, drive.Files.Values.Select(f => f.Name.Split('/')[0]).Distinct().Count());

            // Signed in again, with notes already there.
            start = page.StartWithGoogle(); ask = await Dialog<PasswordBox>(window);
            Check("joining asks for the password once", 1, SyncCheck.All<PasswordBox>(ask).Count());
            SyncCheck.All<PasswordBox>(ask).Single().Password = "not the password"; await Task.Delay(200); Press(window, "PrimaryButton");
            Check("a wrong one is refused", true, await Until(() => SyncCheck.All<PasswordBox>(ask).Single().Description as string == "That isn't the sync password"));
            SyncCheck.All<PasswordBox>(ask).Single().Password = Password; await Task.Delay(200); Press(window, "PrimaryButton"); await start;
            await Until(() => window.Syncing.LastAt != null);
            Check("joining keeps one copy of the note", (true, 1), (window.Syncing.On, window.Notes.Notes.Count));
            window.RequestClose();

            Google.Client = null; mine = Path.Combine(root, "plain"); window = Start(); window.ShowSync(true);
            Check("without a Google client, only a folder is offered", false, window.SyncView.OffersGoogle);
            await Shot(window.Content, "google-none"); window.RequestClose();
        }
        catch (Exception ex) { failed++; log.WriteLine("FAIL " + ex); }
        other?.Dispose(); keep.RequestClose();
        try { Directory.Delete(root, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log.WriteLine($"     left behind: {root}"); }
        log.WriteLine(failed == 0 ? "ALL PASSED" : $"{failed} FAILED");
        log.Flush();
        Environment.Exit(failed == 0 ? 0 : 1);
    }
}
#endif
