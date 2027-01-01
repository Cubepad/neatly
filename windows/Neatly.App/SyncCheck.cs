#if DEBUG
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Neatly.Core;
using Neatly.Core.Sync;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace NeatlyApp;

/// <summary>
/// Photos and sync in the real window, against a pretend second device: Neatly.exe --check sync report.txt
/// Pictures of the window are saved beside the report.
/// </summary>
internal static class SyncCheck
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
        string mine = Path.Combine(root, "mine"), theirs = Path.Combine(root, "theirs"), shared = Path.Combine(root, "shared");
        Directory.CreateDirectory(shared);
        var shots = Path.GetDirectoryName(Path.GetFullPath(report))!;
        MainWindow.AnyWeb ??= new Pictures.PretendWeb([]); // Nothing here should open real pages.
        var keep = new MainWindow(Path.Combine(root, "keep")); keep.Activate(); // The app ends with its last window.
        MainWindow Start() { var w = new MainWindow(mine); opened(w); w.Activate(); return w; }
        async Task Shot(UIElement what, string name)
        {
            await Task.Delay(400);
            await Pictures.Take(what, Path.Combine(shots, name + ".png"));
        }
        NoteStore? other = null;
        var at = new DirectoryInfo(AppContext.BaseDirectory);
        while (at != null && !File.Exists(Path.Combine(at.FullName, "fixtures", "backup.json"))) at = at.Parent;
        var fixtures = Path.Combine(at?.FullName ?? ".", "fixtures", "backup.json");
        try
        {
            var window = Start(); var e = window.TextEditor;
            window.Import(Backup.Load(File.ReadAllBytes(fixtures))); await Task.Delay(300);

            // ---- Photos ----
            window.New(false); var note = window.OpenNote!;
            var big = await Picture(3000, 1500, clear: false);
            await window.AddPhotos(note, [() => Task.FromResult(Open(big)), () => Task.FromResult(Open([1, 2, 3]))]);
            Check("a picture is added, and one that isn't a picture is left out", 1, note.Photos.Count);
            var stored = window.Notes!.Photos.Read(note.Photos[0])!;
            Check("it's shrunk and saved as a JPEG", (0xFF, 2048u, 1024u), ((int)stored[0], (await Size(stored)).Width, (await Size(stored)).Height));
            await window.AddPhotos(note, [async () => Open(await Picture(300, 400, clear: true))]);
            Check("a see-through one stays a PNG", 0x89, (int)window.Notes.Photos.Read(note.Photos[1])![0]);
            Check("a note with only photos is kept", (false, true), (note.IsBlank, window.Notes.Notes.Contains(note)));
            Check("and is listed as photos", "2 photos", window.Rows.Single(r => r.Note == note).Title);
            Check("photos are shown", 2, window.Photos.Children.Count);
            Check("and drawn", true, await Until(() => window.Photos.Children.OfType<Button>().All(b => b.Content is Border { Child: Image { Source: not null } }), 5));
            window.NoteTitle.Text = "Our trip"; e.Load("Two photos"); window.SaveNow();
            await Shot(window.Content, "photos");
            var first = note.Photos[0];
            foreach (var wait in (int[])[0, 30, 120, 300]) // Faster than a photo can grow and shrink.
            {
                window.ShowPhoto(note, 0); await Task.Delay(wait); window.CloseViewer(); await Task.Delay(wait);
                window.ShowPhoto(note, 1); await Task.Delay(wait); window.New(false); window.Open(note); await Task.Delay(wait);
            }
            e.Load("Two photos"); // Loading isn't typing, so opening the note again cleared it.
            window.RemovePhoto(note, first);
            Check("removing a photo", (1, false), (note.Photos.Count, note.Photos.Contains(first)));
            window.UndoLast();
            Check("undo puts it back in its place", (2, 0, 2), (note.Photos.Count, note.Photos.ToList().IndexOf(first), window.Photos.Children.Count));
            window.MakeCover(note, note.Photos[1]); Check("another photo can be the cover", (1, 2), (note.Photos.ToList().IndexOf(first), window.Photos.Children.Count));
            window.UndoLast(); Check("and that can be undone", 0, note.Photos.ToList().IndexOf(first));
            window.ShowPhoto(note, 0); await Shot(window.Content, "viewer");
            var flip = window.ViewerPane.Children.OfType<FlipView>().Single();
            bool Has(int i) => ((Grid)flip.Items[i]).Children[0] is Image { Source: not null };
            Check("the viewer has the keyboard", true, All<DependencyObject>(window.ViewerPane).Contains(Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(window.Content.XamlRoot) as DependencyObject));
            window.ViewerKey(Windows.System.VirtualKey.Right); await Task.Delay(600);
            Check("an arrow key goes to the next photo", (1, true, true), (flip.SelectedIndex, Has(1), window.ViewerPane.Visibility == Visibility.Visible));
            window.ViewerKey(Windows.System.VirtualKey.Right); Check("and stops at the last", 1, flip.SelectedIndex);
            window.ViewerKey(Windows.System.VirtualKey.Left); await Task.Delay(600); Check("and goes back", (0, true), (flip.SelectedIndex, Has(0)));
            var arrows = All<Microsoft.UI.Xaml.Controls.Primitives.ButtonBase>(flip).ToList();
            Check("clicking an arrow doesn't close the viewer, but clicking beside the photo does", (true, false, true),
                (arrows.Count >= 2, arrows.Any(a => MainWindow.ClickCloses(a, flip) || All<DependencyObject>(a).Any(p => MainWindow.ClickCloses(p, flip))), MainWindow.ClickCloses((Grid)flip.Items[0], flip)));
            var next = (Button)arrows.Single(a => a.Name == "NextButtonHorizontal"); next.Visibility = Visibility.Visible; // It's only there while the pointer is.
            ((Microsoft.UI.Xaml.Automation.Provider.IInvokeProvider)new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(next)).Invoke(); await Task.Delay(800);
            Check("the arrow button goes to the next photo", (1, true, Visibility.Visible), (flip.SelectedIndex, Has(1), window.ViewerPane.Visibility));
            window.ViewerKey(Windows.System.VirtualKey.Escape);
            Check("Esc closes it", (Visibility.Collapsed, 0), (window.ViewerPane.Visibility, window.ViewerPane.Children.OfType<FlipView>().Count()));

            // On its card, a photo is its own shape: nothing's cut off.
            foreach (var (w, h) in ((int, int)[])[(300, 600), (400, 400), (900, 300)])
            {
                window.New(false); var one = window.OpenNote!;
                await window.AddPhotos(one, [async () => Open(await Picture(w, h, clear: false))]);
                PhotoBox? box = null; Image? shown = null;
                await Until(() => (box = All<PhotoBox>(window.CardFor(one)).Single(b => b.Visibility == Visibility.Visible)) is { ActualHeight: > 0 } && (shown = All<Image>(box).Single()).ActualHeight > 0, 5);
                await Task.Delay(200);
                Check($"a {w} by {h} photo fits its card ({box!.ActualWidth:0.#} by {box.ActualHeight:0.#}, photo {shown!.ActualWidth:0.#} by {shown.ActualHeight:0.#})", (true, true), (Math.Abs(box!.ActualWidth / box.ActualHeight / ((double)w / h) - 1) < 0.02, Math.Abs(shown!.ActualWidth - box.ActualWidth) < 3 && Math.Abs(shown.ActualHeight - box.ActualHeight) < 3));
            }
            window.Open(note); e.Load("Two photos");
            foreach (var extra in window.Notes.Notes.Where(n => n != note && n.Photos.Count > 0).ToList()) window.Remove(extra);

            // ---- Turning sync on ----
            window.ShowSync(true); await Shot(window.Content, "sync-off");
            Check("an empty folder has nothing in it", SyncRunner.Found.Nothing, await SyncRunner.Look(shared));
            var setUp = window.SyncView.SetUp(shared);
            await Until(() => Popup(window) != null, 5);
            await Shot(Popup(window)!, "sync-password");
            var boxes = All<PasswordBox>(Popup(window)!).ToList();
            boxes[0].Password = Password; boxes[1].Password = Password + "?"; await Task.Delay(200);
            var button = All<Button>(Popup(window)!).First(b => b.Name == "PrimaryButton");
            Check("two different passwords can't be used", false, button.IsEnabled);
            boxes[1].Password = Password; await Task.Delay(200);
            Check("the same one twice can", true, button.IsEnabled);
            ((Microsoft.UI.Xaml.Automation.Provider.IInvokeProvider)new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(button)).Invoke();
            await setUp;
            Check("sync is on", true, window.Syncing.On);
            Check("and finishes by itself", true, await Until(() => window.Syncing.LastAt != null));

            // ---- The other device ----
            other = NoteStore.Open(theirs, new WindowsKeyProtector());
            Check("the folder now has notes", SyncRunner.Found.Notes, await SyncRunner.Look(shared));
            var wrong = false;
            try { await Task.Run(() => Syncer.OpenKey(new DiskFolder(shared), "not the password")); } catch (SyncKey.WrongPasswordException) { wrong = true; }
            Check("a wrong password is refused", true, wrong);
            var them = await Task.Run(() => Syncer.OpenKey(new DiskFolder(shared), Password));
            var syncer = Syncer.TurnOn(other, new DiskFolder(shared), them!, "Pixel phone", "1.0");
            syncer.Sync();
            string All2(NoteStore s) => string.Join("\n", s.Notes.OrderBy(n => n.Id, StringComparer.Ordinal).Select(n => $"{n.Id} {n.Title} {n.Content} {string.Join(",", n.Photos)} {string.Join(",", n.Items.Select(i => i.Text + i.Checked))}"));
            Check("every note reaches it", All2(window.Notes), All2(other));
            Check("and every photo", true, other.Notes.SelectMany(n => n.Photos).All(other.Photos.Has) && other.Notes.Any(n => n.Photos.Count == 2));
            var there = other.Notes.Single(n => n.Id == note.Id);

            Check("this PC notices the other device", true, await Until(() => window.Syncing.Report?.Devices.Count == 1));
            await Shot(window.Content, "sync-on");
            ((FrameworkElement)window.Content).RequestedTheme = ElementTheme.Dark; await Shot(window.Content, "sync-dark");
            ((FrameworkElement)window.Content).RequestedTheme = ElementTheme.Default;
            window.ShowSync(false);

            void Edit(Note n, Action<Note> change) { var was = NoteStore.Snapshot(n); change(n); other!.Close(n, was); syncer.Sync(); }
            window.Open(note); e.Box.Document.Selection.SetRange(3, 3);
            Edit(there, n => n.Content = "Two photos\nand a line from the phone");
            Check("a change from the other device shows in the open note", true, await Until(() => e.Text == "Two photos\nand a line from the phone"));
            Check("and the cursor stays", 3, e.Value.Start);

            // Both change the text at once: the later one shows, and the other is in the history.
            e.Box.Document.Selection.SetRange(0, 0); e.Box.Document.Selection.TypeText("My ");
            Edit(there, n => n.Content += "!");
            Check("typing while a change arrives saves the other text", true, await Until(() => window.Notes.Versions(note).Any(v => v.Content.EndsWith('!'))));
            Check("keeps what was typed", "My Two photos\nand a line from the phone", e.Text);
            Check("and says so", "This note was also edited on Pixel phone. The other text is in Version history.", window.Said);
            Check("and the other device gets it too", true, await Until(() => { syncer.Sync(); return there.Content == e.Text; }));

            // Keep typing without a pause through several syncs.
            e.Box.Document.Selection.SetRange(0, 0);
            for (var i = 0; i < 60; i++)
            {
                e.Box.Document.Selection.TypeText("z"); await Task.Delay(60);
                if (i % 15 == 0) Edit(there, n => n.Title += ".");
            }
            await Task.Delay(1000);
            Check("typing through several syncs loses no letters", new string('z', 60) + "My Two photos\nand a line from the phone", e.Text);
            Check("and both devices end up the same", true, await Until(() => { syncer.Sync(); return there.Content == e.Text; }));

            var list = window.Notes.Notes.First(n => n.IsChecklist); window.Open(list);
            Edit(other.Notes.Single(n => n.Id == list.Id), n => n.Items[0].Text = "Changed on the phone");
            Check("a checklist changes on screen", true, await Until(() => All<TextBox>(window.Content).Any(t => t.Text == "Changed on the phone")));

            // A photo that comes later than its note.
            var late = other.Photos.Add(big);
            var fresh = other.Create(); fresh.Title = "Late photo"; other.Save(fresh); other.AddPhotos(fresh, [late]);
            syncer.TakeChanges(); var changes = syncer.Merge(syncer.Read()); syncer.Write(changes); syncer.Finish(changes);
            Check("a note arrives before its photo", true, await Until(() => window.Notes.Notes.Any(n => n.Title == "Late photo")));
            window.Open(window.Notes.Notes.Single(n => n.Title == "Late photo")); await Until(() => window.Syncing.Report?.PhotosWaiting == 1); await Shot(window.Content, "photo-waiting");
            Check("and says it's on its way", true, All<TextBlock>(window.Photos).Any(t => t.Text == "This photo hasn't arrived yet"));
            syncer.Photos(changes);
            Check("then the photo appears by itself", true, await Until(() => window.Photos.Children.OfType<Button>().Any(b => b.Content is Border { Child: Image { Source: not null } })));

            other.DeleteForever([fresh]); syncer.Sync();
            Check("deleting the open note elsewhere closes it", true, await Until(() => window.OpenNote?.Title != "Late photo" && window.Notes.Notes.All(n => n.Title != "Late photo")));

            // ---- Closing, opening, and things going wrong ----
            window.Open(note); window.NoteTitle.Text = "Closed straight away"; await Task.Delay(30); window.RequestClose();
            syncer.Sync();
            Check("closing the app sends the last change", "Closed straight away", there.Title);
            Edit(there, n => n.Title = "Changed while closed");
            window = Start(); e = window.TextEditor;
            Check("opening it again carries on", true, await Until(() => window.Notes!.Notes.Any(n => n.Title == "Changed while closed")));

            var moved = shared + "2"; window.ShowSync(true);
            for (var tries = 0; ; tries++) try { Directory.Move(shared, moved); break; } catch (IOException) when (tries < 20) { await Task.Delay(200); }
            await window.Syncing.Run();
            await Until(() => window.Syncing.Problem != null);
            Check("a missing folder stops it", SyncProblem.FolderMissing, window.Syncing.Problem);
            await Shot(window.Content, "sync-stopped");
            var kept = window.Notes!.Notes.Count;
            await window.Syncing.ChangeFolder(moved);
            Check("choosing where it went carries on", ((SyncProblem?)null, kept), (window.Syncing.Problem, window.Notes.Notes.Count));
            Directory.Delete(Path.Combine(moved, Directory.GetDirectories(moved).Select(Path.GetFileName).Single(d => d != syncer.DeviceId)!), true);
            await window.Syncing.Run();
            Check("this PC's files disappearing stops it", SyncProblem.OwnFilesMissing, window.Syncing.Problem);
            await window.Syncing.WriteAgain();
            Check("and they can be put back", ((SyncProblem?)null, 2), (window.Syncing.Problem, Directory.GetDirectories(moved).Length));
            await window.Syncing.ChangePassword("another password entirely");
            Check("the new password opens it", true, await Task.Run(() => Syncer.OpenKey(new DiskFolder(moved), "another password entirely") != null));
            await window.Syncing.RemoveDevice(syncer.DeviceId);
            Check("a device can be removed", (1, kept), (Directory.GetDirectories(moved).Length, window.Notes.Notes.Count));
            await window.Syncing.TurnOff();
            Check("sync turns off and keeps the notes", (false, kept), (window.Syncing.On, window.Notes.Notes.Count));
            window.RequestClose();
        }
        catch (Exception ex) { failed++; log.WriteLine("FAIL " + ex); }
        other?.Dispose(); keep.RequestClose();
        try { Directory.Delete(root, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log.WriteLine($"     left behind: {root}"); }
        log.WriteLine(failed == 0 ? "ALL PASSED" : $"{failed} FAILED");
        log.Flush();
        Environment.Exit(failed == 0 ? 0 : 1);
    }

    internal static UIElement? Popup(MainWindow w) => (w.Content.XamlRoot is { } shown ? VisualTreeHelper.GetOpenPopupsForXamlRoot(shown) : []).Select(p => p.Child).FirstOrDefault(c => c is ContentDialog);

    internal static IEnumerable<T> All<T>(DependencyObject o) where T : DependencyObject
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(o); i++)
        {
            var child = VisualTreeHelper.GetChild(o, i);
            if (child is T t) yield return t;
            foreach (var inner in All<T>(child)) yield return inner;
        }
    }

    internal static IRandomAccessStream Open(byte[] bytes) => new MemoryStream(bytes).AsRandomAccessStream();
    private static async Task<(uint Width, uint Height)> Size(byte[] image) { var d = await BitmapDecoder.CreateAsync(Open(image)); return (d.PixelWidth, d.PixelHeight); }

    internal static Task<byte[]> Picture(int width, int height, bool clear)
    {
        var pixels = new byte[width * height * 4];
        for (var y = 0; y < height; y++)
            for (var x = 0; x < width; x++)
            {
                var i = (y * width + x) * 4;
                (pixels[i], pixels[i + 1], pixels[i + 2], pixels[i + 3]) = ((byte)(x * 255 / width), 140, (byte)(y * 255 / height), (byte)(clear && x < width / 2 ? 0 : 255));
            }
        return Encode(pixels, width, height, BitmapAlphaMode.Straight);
    }

    internal static async Task<byte[]> Encode(byte[] pixels, int width, int height, BitmapAlphaMode alpha)
    {
        using var output = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, output);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, alpha, (uint)width, (uint)height, 96, 96, pixels);
        await encoder.FlushAsync();
        var bytes = new byte[output.Size]; output.Seek(0);
        await output.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        return bytes;
    }
}
#endif
