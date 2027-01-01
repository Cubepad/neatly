#if DEBUG
using System.Diagnostics;
using System.Text;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>
/// Drives the real window, with its own temporary notes, and writes a report: Neatly.exe --check notes.json report.txt
/// Add "everyday" or "large" for only what most people do, or only very long notes and lists.
/// This covers what unit tests can't, such as whether Windows' text box really keeps Neatly's text intact.
/// </summary>
internal static class WindowCheck
{
    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern nint SendMessageW(nint window, uint message, nint w, nint l);

    public static async Task Run(Action<MainWindow> opened, string file, string report, string part = "")
    {
        // Written line by line, so a hang shows where it happened.
        using var log = new StreamWriter(report) { AutoFlush = true }; var failed = 0;
        void Check(string name, object? expected, object? actual)
        {
            var ok = Equals(expected, actual);
            if (!ok) failed++;
            log.WriteLine($"{(ok ? "ok  " : "FAIL")} {name}{(ok ? "" : $"\n       expected {Show(expected)}\n       actual   {Show(actual)}")}");
        }
        static string Show(object? o) => System.Text.Json.JsonSerializer.Serialize(o?.ToString());
        static string Contents(MainWindow w) => System.Text.RegularExpressions.Regex.Replace(Encoding.UTF8.GetString(w.Notes!.Export().Save()), "\"exportedAt\": \\d+", "");
        var folders = new List<string>();
        MainWindow Start(string? folder = null)
        {
            if (folder == null) folders.Add(folder = Path.Combine(Path.GetTempPath(), "neatly-check-" + Guid.NewGuid()));
            MainWindow.AnyWeb ??= new Pictures.PretendWeb([]); // Nothing here should open real pages.
            var w = new MainWindow(folder); opened(w); w.Activate();
            return w;
        }
        var window = Start();
        var e = window.TextEditor;
        // Windows reports typing and cursor moves late, and later still on a busy PC, so this waits until the window has nothing left to do.
        async Task Settle()
        {
            for (var i = 0; i < 2; i++)
            {
                await Task.Delay(15);
                var idle = new TaskCompletionSource();
                if (!window.DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, idle.SetResult)) return;
                await idle.Task.WaitAsync(TimeSpan.FromSeconds(30));
            }
        }
        async Task Type(string s)
        {
            foreach (var c in s) { e.Box.Document.Selection.TypeText(c == '\n' ? "\r" : c.ToString()); await Settle(); }
        }
        async Task At(int start, int end) { e.Box.Document.Selection.SetRange(start, end); await Settle(); }

                async Task Dialog(ContentDialogButton press, Action<FrameworkElement>? first = null)
                {
                    for (var i = 0; i < 60; i++)
                    {
                        await Task.Delay(50);
                        if (Microsoft.UI.Xaml.Media.VisualTreeHelper.GetOpenPopupsForXamlRoot(window.Content.XamlRoot).Select(p => Inside<ContentDialog>(p.Child)).OfType<ContentDialog>().FirstOrDefault() is not { } d) continue;
                        await Task.Delay(250); first?.Invoke((FrameworkElement)d.Content);
                        var name = press switch { ContentDialogButton.Primary => "PrimaryButton", ContentDialogButton.Secondary => "SecondaryButton", _ => "CloseButton" };
                        var b = Named(d, name)!; ((Microsoft.UI.Xaml.Automation.Provider.IInvokeProvider)new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(b)).Invoke(); await Task.Delay(400); return;
                    }
                    Check("a dialog was expected", true, false);
                }
                static T? Inside<T>(DependencyObject? o) where T : class
                {
                    if (o is T t) return t; if (o == null) return null;
                    for (var i = 0; i < Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(o); i++) if (Inside<T>(Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(o, i)) is { } f) return f;
                    return null;
                }
                static Button? Named(DependencyObject o, string name)
                {
                    if (o is Button b && b.Name == name) return b;
                    for (var i = 0; i < Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(o); i++) if (Named(Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(o, i), name) is { } f) return f;
                    return null;
                }
        try
        {
            var first = window;
            bool Wants(string p) => part == "" || part == p;
            if (Wants("everyday")) await Everyday(); else { window = Start(); e = window.TextEditor; }
            if (Wants("reminders")) await Reminders();
            if (Wants("finding")) await FindingThings();
            if (Wants("moving")) await Moving();
            if (Wants("more")) await More();
            if (Wants("small")) await SmallWindows();
            if (Wants("locked")) await Locked();
            if (Wants("large")) await Large();
            window.RequestClose(); first.RequestClose(); // The app ends with its last window, so that one stays until now.

            async Task More()
            {
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!; var choices = window.Choices;
                async Task Until(Func<bool> done) { for (var i = 0; i < 80 && !done(); i++) await Task.Delay(50); }

                // Your own themes.
                var mine = new ColourTheme("my-a", "Plum", 330, 0.15); window.ShowSettings(true); await Settle();
                window.SettingsPane.KeepTheme(mine); await Settle();
                Check("a theme of your own is kept and used", (mine, 1), (choices.Colours, choices.MyThemes.Count));
                window.SettingsPane.KeepTheme(mine with { Name = "Plum 2", Hue = 340 }); Check("and can be changed", ("Plum 2", 340.0, 1), (choices.Colours.Name, choices.Colours.Hue, choices.MyThemes.Count));
                window.SettingsPane.DropTheme(choices.Colours); Check("deleting it goes back to the first", (Themes.All[0], 0), (choices.Colours, choices.MyThemes.Count));
                window.UndoLast(); Check("and can be undone", ("Plum 2", 1), (choices.Colours.Name, choices.MyThemes.Count));
                window.SettingsPane.DropTheme(choices.Colours);
                var form = new ThemeForm(null); form.Set(140, 18); Check("a new theme is named after its colour", ("Fern Pop", 140.0, 0.18), (form.Theme.Name, form.Theme.Hue, form.Theme.Chroma)); form.Set(359, 3); Check("as on Android", "Ruby Mist", form.Theme.Name);

                // Backups that make themselves.
                var to = Directory.CreateTempSubdirectory("neatly-check-backups-").FullName;
                choices.BackupTo = to; choices.SetBackupPassword("correct horse"); choices.BackupEvery = 1;
                Check("an empty backup isn't made", (false, 0), (await window.BackUpNow(asked: false), Directory.GetFiles(to).Length));
                var keep = store.Create(); keep.Title = "Keep me"; store.Save(keep); Check("a backup is made", (true, 1, true), (await window.BackUpNow(asked: false), Directory.GetFiles(to).Length, choices.BackedUpAt > DateTimeOffset.Now.AddMinutes(-1)));
                var saved = File.ReadAllBytes(Directory.GetFiles(to)[0]); Check("and it's locked with the password", ("Keep me", true), (Backup.Load(saved, "correct horse").Notes[0].Title, BackupCrypto.IsEncrypted(saved)));
                Check("the password isn't written down plainly", false, Directory.GetFiles(window.Notes!.Folder).Any(f => f.EndsWith(".json") && File.ReadAllText(f).Contains("correct horse")));
                Directory.Delete(to, true); Check("a folder that has gone is said", (false, "its folder isn't there"), (await window.BackUpNow(asked: false), choices.BackupProblem)); choices.BackupEvery = 0;

                // Help.
                window.GoHome(); await Settle(); window.ShowHelp(); await Settle(); Check("Help is a page", true, window.HelpShown); var left = window.HelpLeft; window.OpenHelp(); await Task.Delay(600); Check("opening a topic doesn't move the page sideways", left, window.HelpLeft); window.Back(); await Settle(); await Settle(); Check("and back leaves it", false, window.HelpShown);

                Check("something that arrives twice still ends in its place", (1.0, 0f), await window.ArriveTwice());

                // Version history, from its button.
                var old = store.Create(); old.Title = "Old"; old.Content = "first"; store.Save(old); window.Open(old); await Settle(); await window.PressHistory(); await Settle(); Check("with no earlier versions it says so", true, window.Said.StartsWith("No earlier versions"));
                window.UndoLast(); await Task.Delay(500); await window.PressHistory(); await Task.Delay(600); Check("and says so again the next time", (true, 1.0), window.SaidShown);
                var was = NoteStore.Snapshot(old); old.Content = "second"; store.Close(old, was); window.GoHome(); window.Open(old); await Settle(); await window.PressHistory(); await Dialog(ContentDialogButton.Primary); await Settle(); Check("an earlier version can be put back from the list", "first", old.Content);

                // Link previews.
                var web = new Pictures.PretendWeb(await SyncCheck.Picture(300, 200, false)); window.PreviewWeb = web;
                var links = store.Create(); links.Content = "https://example.com/cabins and https://gone.example.net/x"; store.Save(links); window.Open(links);
                await Until(() => window.PageOnCard(links).Contains("Lakeside")); Check("its card shows the page too", "https://example.com/cabins and https://gone.example.net/x||Lakeside cabins for two to six people|Cabin Club", window.PageOnCard(links));
                await Until(() => window.PreviewTexts.Contains("Lakeside")); Check("a link shows its page", true, window.PreviewTexts.Contains("Lakeside cabins for two to six people"));
                await Task.Delay(400); Check("with its picture", "300x200,letter", window.PreviewPictures);
                Check("and one that can't be read shows its address", true, window.PreviewTexts.Contains("gone.example.net/x")); var asked = web.Asked;
                window.GoHome(); window.Open(links); await Task.Delay(300); Check("a page isn't read twice", asked, web.Asked);
                window.TogglePreviews(); await Settle(); Check("previews can be hidden for a note", (false, false, "Show previews"), (links.ShowLinkPreviews, window.PreviewsOpen, window.PreviewsAsk)); window.TogglePreviews();
                var bare = store.Create(); bare.Content = "https://example.com/bare"; store.Save(bare); window.GoHome(); await Until(() => window.PageOnCard(bare).Contains("Lakeside"));
                Check("a note that's only a link isn't shown as an address", "Lakeside cabins for two to six people||Lakeside cabins for two to six people|Cabin Club", window.PageOnCard(bare));
                Check("and has the page's picture large", (true, false), (window.BigPage(bare), window.BigPage(links)));
                bare.Title = "Ask Sam"; store.Save(bare); window.GoHome(); await Settle(); Check("with a title of its own, the page's is under it", "Ask Sam|Lakeside cabins for two to six people|Lakeside cabins for two to six people|Cabin Club", window.PageOnCard(bare));
                var typed = store.Create(); window.Open(typed); var soFar = web.Asked; typed.Content = "https://example.com/hal"; store.Save(typed); window.SaveNow(); await Task.Delay(300); typed.Content = "https://example.com/half"; store.Save(typed); window.GoHome(); await Until(() => window.PageOnCard(typed).Contains("Lakeside")); await Task.Delay(1500);
                Check("an address that's still being typed isn't opened", soFar + 2, web.Asked); asked = web.Asked;
                choices.LinkPreviews = false; window.PreviewsChanged(); await Settle(); var other = store.Create(); other.Content = "https://example.com/another"; store.Save(other); window.Open(other); await Task.Delay(300);
                Check("turned off, nothing is read", (asked, "", ""), (web.Asked, window.PreviewTexts, window.PageOnCard(links) + window.PageOnCard(other))); choices.LinkPreviews = true;

                // Turning a note into a list and back.
                var plan = store.Create(); plan.Title = "Plan"; plan.Content = "# Trip\n- **Book** the train\n\n> Pack light!"; store.Save(plan); window.Open(plan); await Settle(); window.Turn(); await Settle();
                Check("a note becomes a checklist", (true, true, "Trip,Book the train,Pack light!", "Turn into text"), (plan.IsChecklist, window.ShowsList, string.Join(",", plan.Items.Select(i => i.Text)), window.TurnSays));
                Check("what it said before is in its history", "# Trip\n- **Book** the train\n\n> Pack light!", store.Versions(plan)[0].Content);
                window.UndoLast(); await Settle(); Check("that can be undone", (false, false, "# Trip\n- **Book** the train\n\n> Pack light!"), (plan.IsChecklist, window.ShowsList, plan.Content));
                window.Turn(); await Settle(); plan.Tick(plan.Items[1], true); store.Save(plan); window.Turn(); await Settle(); Check("and back into text", "☐ Trip\n☑ Book the train\n☐ Pack light!", plan.Content);
                var empty = store.Create(); window.Open(empty); await Settle(); window.Turn(); await Settle(); Check("an empty note can become a list too", (true, true, 1), (store.Has(empty), window.ShowsList, empty.Items.Count)); window.GoHome();

                // Sketches.
                window.Open(other); window.Sketch(); await Settle(); var pad = window.Pad!; await Pictures.Doodle(pad); Check("lines are drawn", 5, pad.Count);
                pad.Undo(); pad.Undo(); Check("and undone", 3, pad.Count); pad.Redo(); Check("and redone", 4, pad.Count);
                pad.Draw([new(300, 300), new(310, 300)], erase: true); Check("the eraser takes a whole line", 3, pad.Count); pad.Undo(); Check("which undo brings back", 4, pad.Count);
                await pad.Finish(); await Until(() => other.Photos.Count > 0); var drawing = store.Photos.Read(other.Photos[0]); var size = PhotoStore.SizeOf(drawing) ?? default;
                Check("it's added to the note", (1, true, true, true), (other.Photos.Count, other.Photos[0].StartsWith("sk-"), window.Pad == null, drawing != null)); var across = (double)size.Width / size.Height; Check("with no more paper than it needs", true, across is > 1.3 and < 1.8);
                window.Sketch(); await Settle(); window.Pad!.Key(Windows.System.VirtualKey.Escape, false, false); await Settle(); Check("Esc closes an empty one", (true, 1), (window.Pad == null, other.Photos.Count));

                // Sharing as a picture.
                var long_ = store.Create(); long_.Content = new string('a', 1201); store.Save(long_); Check("only what fits is shared as a picture", (true, false), (ShareCard.Fits(other), ShareCard.Fits(long_)));
                var (content, take) = await window.ShareForm(other); var host = (Microsoft.UI.Xaml.Controls.Panel)window.Content; host.Children.Add(content); await Settle(); var png = await take(); host.Children.Remove(content);
                Check("the picture is sharp", (true, true), (Math.Abs((PhotoStore.SizeOf(png)?.Width ?? 0) - ShareCard.Width * 3) <= 3, PhotoStore.SizeOf(png)?.Height > 400));
            }

            async Task Locked()
            {
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!; byte[] secret = [1, 2, 3]; var (asks, afresh, answer) = (0, false, HelloAnswer.Yes);
                Hello.Pretend = f => { asks++; afresh = f; return (answer, answer == HelloAnswer.Yes ? secret : null); };
                string Listed() => string.Join(",", window.Rows.Select(r => r.Title));
                Note Make(string title, string text) { var n = store.Create(); n.Title = title; n.Content = text; store.Save(n); return n; }
                var diary = Make("Diary", "Dear https://example.com/x"); var plain = Make("Plain", "see [[Diary]]"); store.SetPinned(diary, true);
                window.BuildNav(); window.GoHome(); await Settle();

                // The first time there's a code to keep, but nothing happens if you back out of Windows Hello.
                window.GoToLocked(); await Settle(); Check("with nothing locked there's a way to set it up", (true, 0), (window.LockPageShown, asks)); window.GoHome(); window.Open(diary); await Settle();
                answer = HelloAnswer.No; await window.LockNotes([diary]); Check("cancelling leaves the note alone", (1, true, true, false), (asks, store.Notes.Contains(diary), window.OpenNote == diary, store.HasVault));
                answer = HelloAnswer.Yes; var code = ""; var locking = window.LockNotes([diary]); await Dialog(ContentDialogButton.Primary, c => code = ((TextBlock)((Grid)((StackPanel)c).Children[1]).Children[0]).Text); await locking; await Settle();
                Check("locking takes it out of the notes", ("Plain", 1, true, 29), (Listed(), store.LockedCount, afresh, code.Length)); Check("and says where it is", "Note locked. Find it under Locked.", window.Said);
                window.SearchBox.Text = "Dear"; await Task.Delay(500); Check("searching doesn't find it", "", Listed()); window.SearchBox.Text = ""; await Settle();
                window.UndoLast(); await Settle(); Check("Show goes there", ("Locked", "Diary", false), (window.Heading, Listed(), window.LockPageShown)); window.Open(diary); await Settle();
                Check("it can be read, out of sight of screenshots", ("Dear https://example.com/x", true), (e.Text, window.IsHiddenFromScreenshots)); Check("with no look at what it links to", "", window.PreviewTexts);
                Check("it can't be copied or shown elsewhere", "Pin,Archive,Duplicate,History,Template,Share,Float", string.Join(",", window.MissingActions()));
                e.FocusText(); await At(4, 4); await Type(" old"); window.KeepOnTop(diary); Check("nor kept on top", 0, window.Smalls.Count);
                window.PickWith(diary, false); Check("nor selected", false, window.Picking);

                // Shutting them.
                SendMessageW(WinRT.Interop.WindowNative.GetWindowHandle(window), PcLock.SessionChange, PcLock.Locked, 0); await Settle(); await Settle();
                Check("locking the PC locks them, with what was typed saved", (false, "", true, false), (store.IsVaultOpen, Listed(), window.LockPageShown, window.IsHiddenFromScreenshots)); Check("the page doesn't keep the text", ("", "", true), (e.Text, window.NoteTitle.Text, window.OpenNote == null));
                window.Back(); await Settle(); await Settle(); Check("going back doesn't show it", false, window.OpenNote == diary);
                window.New(false); await Settle(); Check("a new note goes to the others", true, store.Notes.Contains(window.OpenNote!)); window.NoteTitle.Text = "New"; await Settle(); window.SaveNow();
                window.GoToLocked(); await window.OpenLocked(); await Settle(); Check("Windows Hello opens them", ("Diary", "Dear old https://example.com/x"), (Listed(), diary.Content));
                window.LockAfter = TimeSpan.FromHours(1); window.LookAtLock(); Check("they stay open while you're there", true, store.IsVaultOpen); window.GoHome(); await Settle(); window.LockAfter = TimeSpan.Zero; window.LookAtLock(); Check("and lock a while after you've left", false, store.IsVaultOpen); window.LockAfter = TimeSpan.FromMinutes(5);
                window.GoToLocked(); await window.OpenLocked(); window.New(true); await Settle(); var list = window.OpenNote!; Check("a note made here is locked", (true, true, "Locked"), (store.IsLocked(list), list.IsChecklist, window.Heading)); window.NoteTitle.Text = "Gifts"; await Settle(); await window.AddPhotos(list, [async () => { Windows.Storage.Streams.IRandomAccessStream s = new Windows.Storage.Streams.InMemoryRandomAccessStream(); await s.WriteAsync(System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions.AsBuffer(await SyncCheck.Picture(60, 40, false))); s.Seek(0); return s; }]);
                Check("so is its photo", (1, true, 0), (list.Photos.Count, store.Photos.Has(list.Photos[0]), store.Photos.Names().Count));

                // Losing Windows Hello's key.
                window.RequestClose(); window = Start(folders[^1]); e = window.TextEditor; store = window.Notes!; await Task.Delay(300); window.GoToLocked(); await Settle(); Check("closed and opened again, they're locked", (true, 2, ""), (window.LockPageShown, store.LockedCount, Listed()));
                answer = HelloAnswer.Gone; secret = [9]; var opening = window.OpenLocked(); await Dialog(ContentDialogButton.Primary, c => ((TextBox)((StackPanel)c).Children[1]).Text = "nope"); answer = HelloAnswer.Yes; await Dialog(ContentDialogButton.Primary, c => ((TextBox)((StackPanel)c).Children[1]).Text = code.ToLower());
                Check("the code opens them when Hello can't", (true, "Gifts,Diary"), (await opening, Listed())); window.ShutLocked(); Check("and Hello does from then on", true, await window.OpenLocked());

                // A reminder gives nothing away.
                diary = store.LockedNotes.First(n => n.Title == "Diary"); var shown = new List<(string, string)>(); Reminding.Shown = (t, x) => shown.Add((t, x)); store.SetReminder(diary, NoteStore.Now + 50); store.ExpectReminders(); await Task.Delay(200); window.CheckReminders();
                Check("a reminder doesn't say what's in it", ("Reminder", "Open Neatly to see the note."), shown.Single()); store.SetReminder(diary, null);

                window.RemoveLock(diary); await Settle(); Check("removing the lock", ("Gifts", "Lock removed", true), (Listed(), window.Said, store.Notes.Contains(diary))); window.UndoLast(); await Settle(); Check("and it's back with the others", (true, "Diary"), (window.OpenNote == diary, window.NoteTitle.Text));
                window.GoToLocked(); await Settle(); window.Remove(store.LockedNotes.Single()); await Settle(); Check("a locked note can be deleted", (0, ""), (store.LockedCount, Listed()));
                Hello.Pretend = null;
            }

            async Task SmallWindows()
            {
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!; async Task Long() { await Task.Delay(900); }
                Note Make(string title, string text) { var n = store.Create(); n.Title = title; n.Content = text; store.Save(n); return n; }
                Note a = Make("A", "one"), b = Make("B", "two [[A]]"); var list = store.Create(true); list.Title = "L"; list.Items[0].Text = "x1"; list.InsertItem(1).Text = "y1"; store.Save(list);
                window.BuildNav(); window.GoHome(); await Settle();

                window.Open(a); await Settle(); window.KeepOnTop(a); await Long();
                var small = window.Smalls[0]; Check("a note gets its own window, on top", ("A|one", true, false), (small.Seen, small.IsOnTop, window.OpenNote == a));
                small.Text.FocusText(); await Settle(); small.Text.Box.Document.Selection.SetRange(3, 3); small.Text.Box.Document.Selection.TypeText(" and more"); await Long();
                Check("typing there is saved", ("one and more", false), (a.Content, a.Dirty)); small.TitleText.Text = "A2"; await Long(); Check("so is the title", ("A2", "A2"), (a.Title, small.Title));
                window.KeepOnTop(a); Check("asking again doesn't make another", 1, window.Smalls.Count);
                a.Content = "from the phone"; store.Save(a); window.SaveNow(); window.GoHome(); await Settle(); Check("a change from elsewhere shows", "A2|from the phone", small.Seen);
                window.Open(a); await Settle(); Check("opening it in the main window closes the small one", (0, true, "from the phone"), (window.Smalls.Count, window.OpenNote == a, e.Text));
                Check("what it said before is in its history", true, store.Versions(a).Any(v => v.Content == "one"));

                window.KeepOnTop(list); await Long(); small = window.Smalls[0]; Check("a checklist can be on top too", "L|x1,y1", small.Seen);
                small.TickAt(0).IsChecked = true; var peer = new Microsoft.UI.Xaml.Automation.Peers.CheckBoxAutomationPeer(small.TickAt(1)); ((Microsoft.UI.Xaml.Automation.Provider.IToggleProvider)peer).Toggle(); await Long();
                Check("ticking there is saved", "x1,y1:True", string.Join(",", list.Items.Select(i => i.Text)) + ":" + list.Items[1].Checked);
                window.Trash(list); await Long(); Check("a note that's deleted closes its window", 0, window.Smalls.Count);

                // The shortcut, as Windows sends it.
                window.UseQuickKey(); _ = SendMessageW(WinRT.Interop.WindowNative.GetWindowHandle(window), QuickKey.HotKey, 1, 0); await Long(); var before = store.Notes.Count;
                Check("the shortcut opens a quick note", (1, "|"), (window.Smalls.Count, window.Smalls[0].Seen)); Check("that isn't in the list yet", false, window.Rows.Any(r => r.Note.IsBlank));
                window.QuickNote(); Check("an empty one is used again", 1, window.Smalls.Count); small = window.Smalls[0]; small.Shut(); await Settle(); Check("and leaves nothing behind", (0, before - 1), (window.Smalls.Count, store.Notes.Count));
                window.QuickNote(); await Long(); small = window.Smalls[0]; small.Text.FocusText(); await Settle(); small.Text.Box.Document.Selection.TypeText("call Sam"); small.Shut(); await Settle(); Check("a written one is kept", true, store.Notes.Any(n => n.Content == "call Sam"));

                window.KeepOnTop(a); window.KeepOnTop(b); await Long(); Check("there can be several", 2, window.Smalls.Count);
                window.Smalls[1].TitleText.Text = "B at the end"; window.RequestClose(); window = Start(folders[^1]); e = window.TextEditor; await Task.Delay(300); Check("closing Neatly saves and closes them", (0, true), (window.Smalls.Count, window.Notes!.Notes.Any(n => n.Title == "B at the end")));
                window.Notes!.SetColor(window.Notes.Notes.First(n => n.Title == "A2"), "mint");
            }

            async Task Moving()
            {
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!;
                Note Make(string title, string text) { var n = store.Create(); n.Title = title; n.Content = text; store.Save(n); Thread.Sleep(3); return n; }
                Note a = Make("A", "milk [[B]]"), b = Make("B", "oats"), c = Make("C", "milk"); var home = store.AddLabel("Home"); store.SetLabel(c, home.Id, true);
                string Where() => window.Heading.Split(' ')[0] + ":" + (window.ListShown || window.Choices.NoteBeside ? "" : "over:") + window.OpenNote?.Title;
                async Task<string> Do(Action act) { act(); await Settle(); await Settle(); return Where().Replace(Times.Greeting.Split(' ')[0], "Notes"); }
                window.PutBeside(false); window.BuildNav(); window.GoHome(); await Settle();

                // With notes opening over the list.
                Check("there's nowhere to go at first", (false, false), (window.CanGoBack, window.CanGoForward));
                Check("a note opens over the list", "Notes:over:A", await Do(() => window.Open(a)));
                Check("clicking Notes in the menu closes it", "Notes:", await Do(() => window.ClickMenu("Notes")));
                Check("forward opens it again", "Notes:over:A", await Do(window.Forward));
                Check("back closes it", "Notes:", await Do(window.Back));
                await Do(window.Forward); Check("so does Esc, and forward still opens it", ("Notes:", "Notes:over:A"), (await Do(window.CloseNote), await Do(window.Forward)));
                Check("a link goes on to another note", "Notes:over:B", await Do(() => window.OpenLinked("B")));
                Check("closing that goes to the list", "Notes:", await Do(() => window.ClickMenu("Notes")));
                Check("and back and forward know both", ("Notes:over:A", "Notes:", "Notes:over:B", false), (await Do(window.Back), await Do(window.Forward), await Do(window.Forward), window.CanGoForward));
                await Do(window.CloseNote); Check("pages are places too", "Archive:", await Do(() => window.ClickMenu("Archive")));
                await Do(() => window.ClickMenu("Home")); await Do(() => window.Open(c)); await Do(() => window.ShowSettings(true));
                Check("back from settings is the note you had open", ("Home:over:C", false), (await Do(window.Back), window.SettingsShown));
                Check("then its label, the archive and the notes", ("Home:", "Archive:", "Notes:"), (await Do(window.Back), await Do(window.Back), await Do(window.Back)));
                Check("and forward through them again", ("Archive:", "Home:", "Home:over:C"), (await Do(window.Forward), await Do(window.Forward), await Do(window.Forward)));
                await Do(window.Forward); Check("to settings", (true, false), (window.SettingsShown, window.CanGoForward)); await Do(() => window.ClickMenu("Notes"));
                window.SearchBox.Text = "mi"; await Task.Delay(300); window.SearchBox.Text = "milk"; await Task.Delay(300); await Do(() => window.Open(a));
                Check("back from a note you searched for is the search", ("Search:", "milk"), (await Do(window.Back), window.SearchBox.Text));
                Check("and then what was there before it", ("Notes:", ""), (await Do(window.Back), window.SearchBox.Text));
                await Task.Delay(300); Check("forward searches again", ("Search:", "milk", 2), (await Do(window.Forward), window.SearchBox.Text, window.Rows.Count));
                await Task.Delay(300); await Do(window.Forward); await Task.Delay(300); Check("and opens the note from it", "Search:over:A", await Do(() => { }));
                await Do(window.GoHome); await Do(() => window.Open(b)); await Do(() => window.Trash(b)); Check("a note you threw away isn't a place", ("Notes:", false), (await Do(() => { }), window.CanGoForward));
                await Do(() => window.New(false)); await Do(window.Back); Check("nor is an empty one you left", ("Notes:", false), (await Do(() => { }), window.CanGoForward));

                // With them beside it.
                await Do(() => window.PutBeside(true)); await Do(() => window.Open(a)); await Do(() => window.Open(c)); Check("beside the list, back is the note before", ("Notes:A", "Notes:C"), (await Do(window.Back), await Do(window.Forward)));
                store.DeleteLabel(home); window.BuildNav(); for (var i = 0; i < 40 && window.CanGoBack; i++) await Do(window.Back); Check("back ends at the beginning", (false, true), (window.CanGoBack, window.CanGoForward));
            }

            async Task FindingThings()
            {
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!;
                string Cards() => string.Join(", ", window.Cards.Select(c => c is RowGroup g ? "[" + g + "]" : ((NoteRow)c).Title));
                string States() => string.Join(" ", store.Notes.OrderBy(n => n.CreatedAt).Select(n => n.Title + (n.IsPinned ? "+" : "") + (n.IsArchived ? "=" : "") + (n.IsTrashed ? "-" : "")));
                Note Make(string title, string text, bool list = false)
                {
                    var n = store.Create(list); n.Title = title; if (list) n.Items[0].Text = text; else n.Content = text; store.Save(n); Thread.Sleep(3); return n;
                }

                // Searching with filters.
                var home = store.AddLabel("Home", "mint", "home"); var work = store.AddLabel("Work");
                Note a = Make("A", "milk"), b = Make("B", "milk [[A]]"), c = Make("C", "milk", true), d = Make("D", "https://x.org milk"), old = Make("E", "milk");
                store.SetLabel(a, home.Id, true); store.SetLabel(b, work.Id, true); store.SetColor(b, "sky"); store.SetPinned(c, true); store.SetArchived(d, true); store.Trash(old);
                window.BuildNav(); window.SaveNow(); window.Open(a); await Settle();
                Check("labels have their icon on cards", ("Home", "\uE80F"), (window.Rows.Single(r => r.Note == a).Labels[0].Name, window.Rows.Single(r => r.Note == a).Labels[0].Glyph));
                window.SearchBox.Text = "milk"; await Task.Delay(300);
                Check("a search looks in the archive too, but not the trash", ("D, C, B, A", "Search", a), (Cards(), window.Heading, window.OpenNote));
                window.Narrow(new() { Labels = new HashSet<string> { home.Id, work.Id } }, null); Check("filters narrow it", ("B, A", "Home or Work"), (Cards(), window.FilterText));
                window.Narrow(new() { Labels = new HashSet<string> { home.Id, work.Id }, Colors = new HashSet<string> { "sky" } }, null); Check("more of them narrow it further", "B", Cards());
                window.Narrow(new() { Links = true }, null); window.SearchBox.Text = ""; await Task.Delay(300); Check("filters work without words", "D", Cards());
                window.Narrow(new(), SearchScope.Trash); Check("the trash can be looked through", ("E", "In the trash"), (Cards(), window.FilterText));
                window.GoHome(); await Settle(); Check("leaving the search clears it", ("[Pinned, 1], C, [Everything else, 2], B, A", "", false), (Cards(), window.FilterText, window.Filters.IsActive));

                // Several notes at once.
                window.PickWith(b, false); await Settle();
                Check("selecting starts with the open note", ("B A", "2 selected", a), (string.Join(" ", window.Picks.Select(n => n.Title)), window.Heading, window.OpenNote));
                window.PickWith(c, true); Check("a range can be selected", 3, window.Picks.Count);
                window.PickWith(c, false); window.ArchivePicks(); await Settle();
                Check("they're archived together", ("A= B= C+ D= E-", "C", "2 notes archived", false, c), (States(), Cards().Replace("[Pinned, 1], ", ""), window.Said, window.Picking, window.OpenNote));
                window.UndoLast(); await Settle(); Check("and come back together", ("A B C+ D= E-", a), (States(), window.OpenNote));
                window.PickAll(); window.PinPicks(); await Settle(); Check("pinning pins them all if any isn't", "A+ B+ C+ D= E-", States());
                window.PickAll(); window.PinPicks(); window.PickAll(); window.ColourPicks("rose"); await Settle(); Check("colour", ("A B C D= E-", "rose rose rose"), (States(), $"{a.Color} {b.Color} {c.Color}"));
                window.Open(a); e.Box.Focus(FocusState.Programmatic); await At(4, 4); await Type(" now");
                window.StartPicking(a); window.PickWith(c, false); window.TrashPicks(); await Settle();
                Check("trash takes them, and keeps what was just typed", ("A- B C- D= E-", "milk now", b), (States(), a.Content, window.OpenNote)); window.UndoLast(); await Settle();
                window.New(false); await Settle(); window.PickAll(); await Settle(); Check("an empty new note isn't selected", ("C B A", (Note?)null), (string.Join(" ", window.Picks.Select(n => n.Title).OrderDescending()), window.OpenNote)); window.StopPicking();

                window.Open(a); window.StartPicking(a); window.PickWith(b, false); window.MergePicks(); await Settle();
                var merged = window.OpenNote!;
                Check("merging opens the new note", ("A- B- C D= E- A", "milk now\n\n## B\nmilk [[A]]", "2 notes merged."), (States(), merged.Content, window.Said)); Check("with every label", 2, merged.LabelIds.Count);
                window.UndoLast(); await Settle(); Check("which can be undone", ("A B C D= E-", false), (States(), store.Notes.Contains(merged)));
                window.StartPicking(c); window.ShowSettings(true); Check("going somewhere else stops selecting", false, window.Picking); window.ShowSettings(false);

                // Links.
                var trip = Make("Trip to Lisbon", "pack"); Make("Train times", "9:40", true); window.BuildNav(); window.SaveNow(); window.GoHome(); window.Open(a); await Settle();
                e.Box.Focus(FocusState.Programmatic); await At(8, 8); await Type(", see [["); await Settle();
                Check("typing a link suggests notes, the last edited first", "Train times|Trip to Lisbon|D|C|B", window.LinkRows);
                await Type("tr"); Check("and fewer as you go on", "Train times|Trip to Lisbon", window.LinkRows);
                e.First!(VirtualKey.Down); e.First!(VirtualKey.Enter); await Settle();
                Check("Enter finishes the link", ("milk now, see [[Trip to Lisbon]]", ""), (e.Text, window.LinkRows));
                await Type(" ok"); await At(20, 20); Check("in a finished link, it can be opened", "Open \u201CTrip to Lisbon\u201D", window.LinkRows);
                e.Press(VirtualKey.Enter, ctrl: true); await Settle(); Check("Ctrl+Enter opens it", (trip, "A"), (window.OpenNote, window.LinkedFrom));
                window.OpenLinked("trip to lisbon"); Check("a note doesn't open itself", trip, window.OpenNote);
                window.OpenLinked("Hotel"); await Settle(); Check("a link to nothing makes the note", ("Hotel", "Created \u201CHotel\u201D", true), (window.OpenNote!.Title, window.Said, store.Notes.Any(n => n.Title == "Hotel")));
                window.OpenLinked("D"); await Settle(); Check("a link can lead to the archive", (d, "Opening an archived note", "Archive"), (window.OpenNote, window.Said, window.Heading));
                window.GoHome(); window.Open(trip); await Settle(); e.Box.Focus(FocusState.Programmatic); await At(0, 4); e.Press(VirtualKey.K, ctrl: true); await Settle(); Check("Ctrl+K makes a link of what's selected", "[[pack]]", e.Text);
                await At(8, 8); await Type(" [[a"); e.First!(VirtualKey.Escape); await Type("x"); Check("Esc puts the suggestions away", ("", false), (window.LinkRows, e.First!(VirtualKey.Enter)));

                // Find and replace.
                e.Box.Focus(FocusState.Programmatic); e.Put(new("Oat and **oat** and\nOATS, coat", 0)); await Settle(); window.OpenFind(true); window.FindWords.Text = "oat"; await Task.Delay(200);
                Check("find counts every match", "1 of 4", window.FindCount);
                window.StepFound(1); Check("next", "2 of 4", window.FindCount); window.StepFound(-1); window.StepFound(-1); Check("previous goes round", "4 of 4", window.FindCount); window.StepFound(1); window.StepFound(1);
                window.ReplaceWords.Text = "rye"; window.ReplaceFound(); await Settle(); Check("replacing one goes on to the next", ("Oat and **rye** and\nOATS, coat", "2 of 3"), (e.Text, window.FindCount));
                window.ReplaceAllFound(); await Settle(); Check("replacing all", ("rye and **rye** and\nryeS, crye", "No matches", "Replaced 3 matches"), (e.Text, window.FindCount, window.Said));
                e.Undo(); await Settle(); Check("one undo brings them all back", ("Oat and **rye** and\nOATS, coat", "1 of 3"), (e.Text, window.FindCount));
                window.StepFound(1); window.CloseFind(); await Settle(); Check("closing selects what was found", ("OATS"[..3], "Oat and **rye** and\nOATS, coat"), (e.Box.Document.Selection.Text, e.Text));
                window.SaveNow(); Check("none of that marks the text", "Oat and **rye** and\nOATS, coat", trip.Content);

                // Templates.
                window.KeepTemplate(window.OpenNote!, "Mine"); Check("a note can be kept as a template", ("Mine", true), (store.Templates.Single().Name, window.Said.StartsWith("Saved as a template")));
                window.New(store.Templates[0]); await Settle(); Check("and started from", ("Trip to Lisbon", false, trip.Content), (window.OpenNote!.Title, window.OpenNote == trip, e.Text));
                window.New(Template.BuiltIn.First(t => t.Name == "Packing list")); await Settle(); window.SaveNow(); Check("so can Neatly's", ("Packing", 6, "orchid"), (window.OpenNote!.Title, window.OpenNote.Items.Count, window.OpenNote.Color));
            }

            async Task Reminders()
            {
                var shown = new List<string>(); Reminding.Shown = (title, text) => shown.Add(title + "|" + text.ReplaceLineEndings("/"));
                string Cards() => string.Join(", ", window.Cards.Select(c => c is RowGroup g ? "[" + g + "]" : ((NoteRow)c).Title));
                if (window != first) window.RequestClose(); window = Start(); e = window.TextEditor; await Task.Delay(300);
                var store = window.Notes!;
                window.New(false); window.NoteTitle.Text = "Call Sam"; await Settle(); e.Box.Focus(FocusState.Programmatic); await Type("about the key\nand the van"); window.SaveNow();
                var sam = window.OpenNote!; var hour = NoteStore.Now + 3_600_000;
                window.SetReminder(sam, hour, "none"); await Settle();
                Check("a reminder is set", ((long?)hour, true), (sam.ReminderAt, window.Said.StartsWith("Reminder set for ")));
                Check("and it's on the note, its card and above the list", (true, true, 1), (window.ReminderText == Times.Reminder(hour), window.Rows.Single(r => r.Note == sam).Reminder == Times.Reminder(hour), window.Coming.Children.Count));
                window.SetReminder(sam, NoteStore.Now - 60_000, "none"); Check("a time that has passed isn't taken", ((long?)hour, "That time has already passed"), (sam.ReminderAt, window.Said));

                window.New(true); window.NoteTitle.Text = "Pack"; await Settle(); window.OpenNote!.Items[0].Text = "Tent"; window.OpenNote.InsertItem(1).Text = "Stove"; window.OpenNote.Items[1].Checked = true; window.SaveNow();
                var pack = window.OpenNote; window.SetReminder(pack, NoteStore.Now + 1200, "daily"); window.SetReminder(sam, NoteStore.Now + 1500, "none");
                await Task.Delay(2600);
                Check("both go off on time, once, with what's left to do", "Pack|\u25CB Tent, Call Sam|about the key/and the van", string.Join(", ", shown));
                Check("the one that repeats is set for tomorrow", "Tomorrow", Times.ReminderDay(pack.ReminderAt!.Value));
                window.GoToReminders(); await Settle();
                Check("Reminders puts them by day", "[Overdue, 1], Call Sam, [Tomorrow, 1], Pack", Cards());
                window.Choices.RemindersShowText = false; shown.Clear();
                window.Follow(Link.In($"\"C:\\x\\Neatly.exe\" \"neatly:snooze/{sam.Id}/10\"")!); await Settle();
                Check("snoozing moves it ten minutes on", true, Math.Abs(sam.ReminderAt!.Value - NoteStore.Now - 600_000) < 5000);
                store.SetReminder(sam, NoteStore.Now + 900); await Task.Delay(1800);
                Check("it can keep quiet about what the note says", "Reminder|Open Neatly to see the note.", string.Join(", ", shown));
                window.Follow(Link.In("neatly:done/" + sam.Id)!); await Settle();
                Check("done takes it away", ((long?)null, "[Tomorrow, 1], Pack"), ((long?)sam.ReminderAt, Cards()));
                window.Follow(Link.In("neatly:note/" + sam.Id)!); await Settle(); Check("clicking one opens its note", sam, window.OpenNote);
                Check("nothing else is taken for a link", "", string.Join(", ", ((string[])["neatly:note/../x", "neatly:delete/" + sam.Id, "--data \\\\x", "neatly:done/" + sam.Id + "ff", ""]).Select(Link.In).OfType<Link>()));

                // In your own words.
                e.Box.Focus(FocusState.Programmatic); await At(0, 0); await Type("Ring back friday at 9\n"); window.SaveNow();
                var choices = window.RemindMe(sam); await Task.Delay(400);
                var inside = (Microsoft.UI.Xaml.Controls.StackPanel)((Microsoft.UI.Xaml.Controls.ScrollViewer)choices.Content).Content;
                var names = inside.Children.OfType<Microsoft.UI.Xaml.Controls.Button>().Select(b => Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(b)).ToList();
                Check("a time written in the note is offered", 1, names.Count(n => n.StartsWith("From your note, ") && n.EndsWith($"{DateTime.Today.AddHours(9):t}")));
                var typed = (Microsoft.UI.Xaml.Controls.StackPanel)inside.Children.First(c => c is Microsoft.UI.Xaml.Controls.StackPanel { Children: [Microsoft.UI.Xaml.Controls.TextBox, ..] });
                var said = (Microsoft.UI.Xaml.Controls.TextBlock)typed.Children[1];
                ((Microsoft.UI.Xaml.Controls.TextBox)typed.Children[0]).Text = "every day at 7pm"; await Settle(); Check("it says when that is as you type", true, said.Text.EndsWith($"{DateTime.Today.AddHours(19):t}, every day"));
                ((Microsoft.UI.Xaml.Controls.TextBox)typed.Children[0]).Text = "whenever"; await Settle(); Check("or that it doesn't know", true, said.Text.StartsWith("Not sure")); choices.Hide();

                // Closed when one is due, then started by Windows.
                shown.Clear(); window.Choices.RemindersShowText = true; window.SetReminder(pack, NoteStore.Now + 1500, "weekly"); window.SetReminder(sam, null, "none");
                var folder = folders[^1]; window.RequestClose(); await Task.Delay(1800);
                Away.Run(folder, null); Check("one that's due while it's closed is shown", "Pack|\u25CB Tent", string.Join(", ", shown));
                Away.Run(folder, null); Away.Run(folder, new(Link.Snooze, pack.Id, 10)); Check("only once", 1, shown.Count);
                window = Start(folder); e = window.TextEditor; await Task.Delay(300);
                Check("and a week later again", 7, Times.DaysUntil(DateOnly.FromDateTime(Times.Here(window.Notes!.NoteById(pack.Id)!.ReminderAt!.Value))));
                window.RequestClose(); window = Start(folder); e = window.TextEditor; Check("the app opens again straight after", 2, window.Notes!.Notes.Count);
                Reminding.Shown = null;
            }

            async Task Everyday()
            {
                var backup = Backup.Load(File.ReadAllBytes(file));
                window.Import(backup);
                await Task.Delay(500);
                Check("every note is restored", backup.Notes.Count, window.Notes!.Notes.Count);
                var original = Contents(window);
                foreach (var row in window.Rows.ToList()) { window.List.SelectedItem = row; await Task.Delay(100); }
                Check("viewing every note changes nothing", original, Contents(window));

                // What a card looks like, rather than what its properties say: once, an outline stayed on the screen after another note was opened.
                var (one, two) = (window.Notes.Notes.First(n => n == window.OpenNote), window.Notes.Notes.First(n => n != window.OpenNote && window.CanSee(n)));
                async Task<byte[]> Card() { await Task.Delay(700); return Pictures.Look(window, window.CardFor(two)); }
                var resting = await Card();
                window.Hover(two, true); Check("a card changes under the pointer", false, Pictures.Same(await Card(), resting));
                window.Hover(two, false); Check("and changes back after it", true, Pictures.Same(await Card(), resting));
                window.Open(two); Check("the open note's card is outlined", false, Pictures.Same(await Card(), resting));
                window.Open(one); Check("and isn't once another is open", true, Pictures.Same(await Card(), resting));

                window.List.SelectedItem = window.Rows[0]; await Task.Delay(200);
                foreach (var n in backup.Notes.Where(n => !n.IsChecklist))
                {
                    Check($"box holds '{n.Title}' exactly", true, e.Load(n.Content)); await Settle();
                    Check($"text of '{n.Title}' reads back", n.Content, e.Text);
                    e.Box.Document.GetText(TextGetOptions.NoHidden, out var seen);
                    var markers = new[] { "**", "==", "~~", "__", "[[", "# " }.Where(m => seen.Contains(m, StringComparison.Ordinal));
                    Check($"markers hidden in '{n.Title}'", "", string.Join(" ", markers));
                }

                e.Load("say **bold** ok"); await At(10, 10); await Type("er");
                Check("typing at the end of bold stays bold", "say **bolder** ok", e.Text);
                await At(0, 0); await Type("I ");
                Check("typing at the start", "I say **bolder** ok", e.Text);

                e.Load("# Title"); await At(0, 0); await Type("My ");
                Check("typing at the start of a heading", "# My Title", e.Text);

                e.Load("one two"); await At(4, 7); e.Toggle(Fmt.Bold); await Settle();
                Check("bold a selection", "one **two**", e.Text);
                e.Toggle(Fmt.Bold); await Settle();
                Check("unbold it", "one two", e.Text);
                e.Undo(); e.Undo(); await Settle();
                Check("undo twice", "one two", e.Text);
                e.Redo(); await Settle();
                Check("redo", "one **two**", e.Text);

                e.Load("a "); await At(2, 2); e.Toggle(Fmt.Bold); await Settle(); await Type("hi"); 
                Check("press bold, then type", "a **hi**", e.Text);
                e.Press(VirtualKey.Back); e.Press(VirtualKey.Back); await Settle();
                Check("backspace the bold word", "a ****", e.Text);
                var moves = 0; void Moved(object s, RoutedEventArgs a) => moves++;
                e.Box.SelectionChanged += Moved; await Task.Delay(500); e.Box.SelectionChanged -= Moved;
                Check("and the cursor stays still inside it", (true, 4), (moves < 5, e.Box.Document.Selection.StartPosition));
                await Type("yo");
                Check("and typing there is bold again", "a **yo**", e.Text);
                e.Press(VirtualKey.Back); e.Press(VirtualKey.Back); await Settle();
                e.Press(VirtualKey.Back); await Settle();
                Check("backspace the empty bold", "a ", e.Text);

                e.Load("- one"); await At(5, 5); await Type("\ntwo\n");
                Check("enter continues a list", "- one\n- two\n- ", e.Text);
                await Type("\n");
                Check("enter on an empty item ends it", "- one\n- two\n", e.Text);
                await Type("after");
                Check("typing after a list", "- one\n- two\nafter", e.Text);
                e.Load("1. one"); await At(6, 6); await Type("\ntwo");
                Check("enter continues numbers", "1. one\n2. two", e.Text);

                e.Load("- item"); await At(2, 2); e.Press(VirtualKey.Back); await Settle();
                Check("backspace at the start of a bullet", "item", e.Text);
                e.Load("a **b** c"); await At(0, 0);
                var stops = new List<int> { e.Value.Start };
                for (var i = 0; i < 6; i++) { e.Press(VirtualKey.Right); stops.Add(e.Value.Start); }
                Check("right arrow skips hidden markers", "0 1 2 5 8 9 9", string.Join(" ", stops));
                stops = [];
                for (var i = 0; i < 6; i++) { e.Press(VirtualKey.Left); stops.Add(e.Value.Start); }
                Check("left arrow skips hidden markers", "8 5 2 1 0 0", string.Join(" ", stops));
                e.Load("x😀**👨‍👩‍👧**"); await At(e.Value.Text.Length, e.Value.Text.Length); e.Press(VirtualKey.Back); await Settle();
                Check("backspace a joined emoji", "x😀****", e.Text);

                e.Load("one\r\ntwo\r\n# three"); await At(7, 7); await Type("!");
                Check("other line endings survive an edit", "one\r\ntwo!\r\n# three", e.Text);

                // The app itself. The steps above wrote their test text into the open note, so start afresh.
                window = Start(); e = window.TextEditor;
                window.Import(Backup.Load(File.ReadAllBytes(file))); await Task.Delay(300);
                var store = window.Notes!; var folder = folders[^1];
                string Rows() => string.Join("|", window.Rows.Select(r => r.Title));
                var start = Rows();
                var lisbon = window.OpenNote!;
                Check("the first note opens", store.Notes.Single(n => n.IsPinned).Title, lisbon.Title);
                window.NoteTitle.Text = "New title"; await At(2, 2); await Type("Our ");
                foreach (var theme in (ElementTheme[])[ElementTheme.Light, ElementTheme.Dark])
                {
                    ((FrameworkElement)window.Content).RequestedTheme = theme; await Task.Delay(150);
                    Check($"{theme} theme keeps the text", true, e.Text.StartsWith("# Our Plan\n", StringComparison.Ordinal));
                }
                await Task.Delay(900);
                Check("it saves itself", false, lisbon.Dirty);
                Check("the list shows the new title", true, Rows().StartsWith("New title|", StringComparison.Ordinal));

                window.New(false); await Task.Delay(100);
                var count = store.Notes.Count;
                window.New(false); await Task.Delay(100);
                Check("an empty note isn't kept", count, store.Notes.Count);
                window.NoteTitle.Text = "Groceries"; await At(0, 0); await Type("oat milk"); await Task.Delay(900);
                var mine = window.OpenNote!;
                Check("new note", ("Groceries", "oat milk", false), (mine.Title, mine.Content, mine.Dirty));

                window.SearchBox.Text = "OAT"; await Task.Delay(300);
                Check("search", "Groceries", Rows());
                window.SearchBox.Text = "nothing has this"; await Task.Delay(300);
                Check("searching doesn't close the open note, or leave it in the list", (mine, ""), (window.OpenNote, Rows()));
                window.SearchBox.Text = "oat"; await Task.Delay(300); e.Box.Focus(FocusState.Programmatic); await At(0, 3); await Type("rye"); window.SaveNow();
                Check("a note you're changing stays in the list", ("rye milk", "Groceries"), (mine.Content, Rows()));
                await At(0, 3); await Type("oat"); window.SaveNow();
                window.SearchBox.Text = ""; await Task.Delay(300);
                Check("clearing the search shows everything", "New title|Groceries|Packing", Rows());

                window.SetPinned(mine, true); await Task.Delay(100);
                Check("pinned notes come first", "Groceries|New title|Packing", Rows());
                Check("pinning keeps it open", mine, window.OpenNote);
                window.Trash(mine); await Task.Delay(100);
                Check("trash takes it off the list and opens the next", ("New title|Packing", lisbon), (Rows(), window.OpenNote));
                window.UndoLast(); await Task.Delay(100);
                Check("undo brings it back, still pinned", ("Groceries|New title|Packing", mine), (Rows(), window.OpenNote));
                window.SetArchived(mine, true); await Task.Delay(100);
                Check("archive", "New title|Packing", Rows());
                window.UndoLast(); window.Trash(mine); await Task.Delay(100);
                window.Remove(mine); await Task.Delay(100);
                Check("delete forever", false, store.Notes.Contains(mine));

                window.New(true); await Task.Delay(100);
                window.NoteTitle.Text = "Two\nlines"; await Task.Delay(900);
                var list = window.OpenNote!;
                window.List.SelectedItem = window.Rows[^1]; await Task.Delay(100);
                window.New(true); var split = window.OpenNote!; split.Items[0].Text = "milk and eggs"; window.SaveNow(); window.New(false); window.Open(split); await Settle();
                var line = window.ItemBox(0)!; line.SelectionStart = 5; window.SplitItem(split, 0, line); await Settle();
                Check("Enter splits a checklist item at the cursor", "milk |and eggs", string.Join("|", split.Items.Select(i => i.Text)));
                window.JoinItem(split, 1); await Settle();
                Check("Backspace at its start joins them again", "milk and eggs", string.Join("|", split.Items.Select(i => i.Text)));
                window.Remove(split); window.Open(list); await Settle();
                var steps = window.Notes.Create(checklist: true); steps.Items[0].Text = "Paint";
                steps.InsertItem(1, 1).Text = "Primer"; steps.InsertItem(2, 1).Text = "Brush"; steps.InsertItem(3).Text = "Tidy"; window.Notes.Save(steps);
                window.BuildNav(); window.SaveNow(); window.Open(steps); await Settle();
                window.TickItem(0); await Settle();
                Check("ticking an item ticks its sub-items", "-xxx xxx-", window.TicksShown + " " + string.Concat(steps.Items.Select(i => i.Checked ? 'x' : '-')));
                Check("and puts them under Completed", "TIDY PAINT* primer* brush*", window.ItemsShown);
                window.ShowDone(false); Check("which can be hidden", "TIDY", window.ItemsShown); window.ShowDone(true);
                window.TickItem(1); await Settle();
                Check("unticking it leaves them", "-xx-", window.TicksShown);
                window.Notes.Save(steps);

                // What the keys do.
                bool Key(int row, Windows.System.VirtualKey key, bool alt = false, bool shift = false) => window.Press(steps, window.ItemAt(row), key, alt, shift, false);
                const Windows.System.VirtualKey tab = Windows.System.VirtualKey.Tab, down = Windows.System.VirtualKey.Down, up = Windows.System.VirtualKey.Up, back = Windows.System.VirtualKey.Back, enter = Windows.System.VirtualKey.Enter;
                window.TickItem(1); window.TickItem(2); await Settle();
                window.ItemAt(3).Box.Focus(FocusState.Programmatic); await Settle();
                Check("Tab makes a sub-item", (true, "PAINT primer brush tidy"), (Key(3, tab), window.ItemsShown));
                Check("but goes on when it can't", (false, false), (Key(3, tab), Key(0, tab)));
                Check("Shift+Tab makes it normal again", (true, "PAINT primer brush TIDY"), (Key(3, tab, shift: true), window.ItemsShown));
                Key(3, up, alt: true); await Settle();
                Check("Alt+Up takes an item past a whole group", "TIDY PAINT primer brush", window.ItemsShown);
                Check("and it keeps the cursor", "Tidy", window.ItemWithCursor?.Box.Text);
                Key(1, up, alt: true); await Settle();
                Check("an item with sub-items takes them along", "PAINT primer brush TIDY", window.ItemsShown);
                Check("and the cursor stays where it was", "Tidy", window.ItemWithCursor?.Box.Text);
                window.ItemAt(0).Box.Select(5, 0); Key(0, enter); await Settle(); window.ItemWithCursor!.Box.Text = "Sand"; await Settle();
                Check("Enter after an item with sub-items adds one of them", "PAINT sand primer brush TIDY", window.ItemsShown);
                window.ItemAt(1).Box.Select(0, 0); Key(1, back); await Settle();
                Check("Backspace at its start makes it normal", "PAINT SAND primer brush TIDY", window.ItemsShown);
                window.ItemAt(1).Box.Select(0, 0); Key(1, back); await Settle();
                Check("and again joins it to the one above, freeing its sub-items", "PAINTSAND PRIMER BRUSH TIDY", window.ItemsShown);
                window.ItemAt(0).Box.Text = "Paint"; await Settle(); Key(1, tab); Key(2, tab); await Settle();

                // Dragging. Rows only look moved until they're let go.
                async Task DragRow(int row, int over, double more) { var (from, to) = (window.ItemTop(row), window.ItemTop(over)); window.StartDrag(steps, window.ItemAt(row), from); window.DragTo((from + to) / 2); window.DragTo(to + more); await Task.Delay(30); }
                var order = string.Concat(steps.Items.Select(i => i.Text));
                await DragRow(0, 3, 0);
                Check("nothing changes while dragging", order, string.Concat(steps.Items.Select(i => i.Text)));
                window.LetGo(); await Settle();
                Check("dragging an item takes its sub-items", "TIDY PAINT primer brush", window.ItemsShown);
                await DragRow(3, 1, -40); window.LetGo(); await Settle();
                Check("a sub-item can go to another item", "TIDY brush PAINT primer", window.ItemsShown);
                await DragRow(1, 0, -200); window.LetGo(); await Settle();
                Check("but not above the first", "TIDY brush PAINT primer", window.ItemsShown);
                await DragRow(0, 2, 2); window.Notes.Save(steps); window.ShowDone(true); window.LetGo(); await Settle();
                Check("a drag that's interrupted changes nothing", "TIDY brush PAINT primer", window.ItemsShown);
                Check("and nothing's left out of place", true, Enumerable.Range(0, 4).All(i => window.ItemAt(i).Translation.Y == 0));

                // Due dates, and tidying the whole list.
                var today = DateOnly.FromDateTime(DateTime.Now);
                (steps.Items[0].Due, steps.Items[2].Due) = (today.AddDays(1), today.AddDays(-1)); window.ShowDone(true); await Settle();
                Check("due dates", ("Due tomorrow", "Overdue, yesterday", Visibility.Collapsed), (window.ItemAt(0).DueChip.Content as string, window.ItemAt(2).DueChip.Content as string, window.ItemAt(1).DueChip.Visibility));
                var picker = window.PickDue(steps, window.ItemAt(0)); await Task.Delay(400);
                var calendar = ((Microsoft.UI.Xaml.Controls.StackPanel)picker.Content).Children.OfType<Microsoft.UI.Xaml.Controls.CalendarView>().Single();
                Check("the calendar shows the day it's due", today.AddDays(1), DateOnly.FromDateTime(calendar.SelectedDates.Single().LocalDateTime));
                calendar.SelectedDates.Clear(); await Task.Delay(300); picker = window.PickDue(steps, window.ItemAt(0)); await Task.Delay(300);
                Check("clicking it again takes the date away", null, steps.Items[0].Due);
                ((Microsoft.UI.Xaml.Controls.StackPanel)picker.Content).Children.OfType<Microsoft.UI.Xaml.Controls.CalendarView>().Single().SelectedDates.Add(new DateTimeOffset(today.AddDays(3).ToDateTime(new(12, 0)))); await Task.Delay(300);
                Check("and another day sets it", today.AddDays(3), steps.Items[0].Due);
                window.Notes.Save(steps); await Settle();
                window.TickItem(1); await Settle();
                window.Tidy(steps, "Removed", steps.RemoveTicked); await Settle();
                Check("removing what's done", "TIDY PAINT primer", window.ItemsShown);
                window.UndoLast(); await Settle();
                Check("can be undone", "TIDY brush* PAINT primer", window.ItemsShown);
                window.Tidy(steps, "Sorted", steps.SortItems); await Settle();
                Check("sorting keeps sub-items with their item", "PAINT primer TIDY brush*", window.ItemsShown);
                window.ItemAt(0).Box.Text = "Paint it"; window.Open(list); await Settle();
                Check("the last thing typed is kept", "Paint it", steps.Items[0].Text);
                window.Open(steps); await Settle();
                window.Remove(steps); window.Open(list); await Settle();
                Check("a checklist with a two-line title", ("Two\nlines", true, 1), (list.Title, list.IsChecklist, list.Items.Count));

                // Empty a note, then use its history: it must not be deleted on the way.
                window.Open(lisbon); await Task.Delay(100);
                var version = store.Versions(lisbon)[0];
                window.NoteTitle.Text = ""; await At(0, e.Value.Text.Length); e.Box.Document.Selection.SetText(TextSetOptions.None, ""); await Settle();
                Check("the note is empty", true, lisbon.IsBlank);
                window.RestoreVersion(lisbon, version); await Task.Delay(200);
                Check("an earlier version comes back", ("Weekend in Lisbon ✈️", true, true), (lisbon.Title, store.Notes.Contains(lisbon), e.Text.StartsWith("# Plan\n", StringComparison.Ordinal)));

                // Close with an edit that hasn't been saved yet, and open the same notes again.
                window.NoteTitle.Text = "Last words"; await Settle();
                var expected = Contents(window).Replace(lisbon.UpdatedAt.ToString(), "");
                var problem = new MainWindow(folder);
                Check("a second copy can't open the same notes", null, problem.Notes);
                problem.Close();
                window.RequestClose(); await Task.Delay(500);
                window = Start(folder); e = window.TextEditor; await Task.Delay(500);
                Check("everything is there after closing and reopening", expected, Contents(window).Replace(lisbon.UpdatedAt.ToString(), ""));
                Check("including the last edit", true, window.Notes!.Notes.Any(n => n.Title == "Last words"));

                // Settings, and sharing the window between the cards and the open note.
                var choices = window.Choices; var root = (FrameworkElement)window.Content; var scale = root.XamlRoot.RasterizationScale;
                async Task Size(int w) { window.AppWindow.Resize(new((int)(w * scale), (int)(800 * scale))); await Task.Delay(300); }
                await Size(1240);
                Check("two columns of cards, with the note beside them", (2, true, true), (window.Columns, window.ListShown, window.NoteShown));
                var half = window.NoteWidth;
                choices.NoteShare = 650; window.LayOut(); await Task.Delay(150);
                Check("a wider note leaves room for one column", (1, true), (window.Columns, window.NoteWidth > half + 100));
                choices.NoteShare = 5; Check("the note can't be made too narrow", Settings.LeastShare, choices.NoteShare);
                choices.NoteShare = 500; window.LayOut(); window.NoteTitle.Text = "Ten days in Lisbon"; await Task.Delay(200);
                var oneLine = window.NoteTitle.ActualHeight;
                await Size(1600); await Size(1240);
                Check("the title stays one line tall when the window shrinks", oneLine, window.NoteTitle.ActualHeight);
                window.NoteTitle.Text = "Ten long days in Lisbon in spring"; choices.NoteShare = 300; window.LayOut(); await Task.Delay(200);
                Check("a long title wraps in a narrow note", true, window.NoteTitle.ActualHeight > oneLine + 20);
                choices.NoteShare = 700; window.LayOut(); await Task.Delay(200);
                Check("and goes back to one line in a wide one", oneLine, window.NoteTitle.ActualHeight);
                choices.NoteShare = 500; await Size(860); await Size(1240);
                Check("it goes back to half", (2, half), (window.Columns, window.NoteWidth));
                choices.Cards = CardLayout.One; window.LayOut(); Check("one column", 1, window.Columns);
                choices.Cards = CardLayout.Fill; window.LayOut();

                var openBefore = window.OpenNote!; window.NoteTitle.Text = "Typed just before hiding"; await Task.Delay(30);
                window.PutBeside(false); await Task.Delay(200);
                Check("hiding the note saves it and leaves only cards", (true, false, (Neatly.Core.Note?)null, false, "Typed just before hiding"), (window.ListShown, window.NoteShown, window.OpenNote, openBefore.Dirty, openBefore.Title));
                Check("more columns fit", true, window.Columns > 2);
                window.Open(openBefore); await Task.Delay(150);
                Check("a note opens over the list", (false, true, openBefore), (window.ListShown, window.NoteShown, window.OpenNote));
                window.CloseNote(); await Task.Delay(150);
                Check("and closes again", (true, false, (Neatly.Core.Note?)null), (window.ListShown, window.NoteShown, window.OpenNote));
                window.New(false); await Task.Delay(100); var before = window.Notes!.Notes.Count; window.CloseNote(); await Task.Delay(100);
                Check("going back from an empty note removes it", before - 1, window.Notes.Notes.Count);
                window.Open(openBefore); window.Trash(openBefore); await Task.Delay(100);
                Check("trashing it goes back to the list", (true, (Neatly.Core.Note?)null), (window.ListShown, window.OpenNote));
                window.UndoLast(); await Task.Delay(100);
                // Do things faster than the cards can fly. Windows fails if the list changes under one that hasn't landed.
                foreach (var wait in (int[])[0, 1, 20, 60, 120, 200])
                {
                    window.Open(openBefore); await Task.Delay(wait); window.SetPinned(openBefore, !openBefore.IsPinned); await Task.Delay(wait); window.CloseNote();
                    await Task.Delay(wait); window.SetPinned(openBefore, !openBefore.IsPinned); await Task.Delay(wait);
                    window.Open(openBefore); await Task.Delay(wait); window.Trash(openBefore); await Task.Delay(wait); window.UndoLast(); await Task.Delay(wait);
                    window.New(false); await Task.Delay(wait); window.CloseNote(); await Task.Delay(wait);
                    window.PutBeside(true); await Task.Delay(wait); window.PutBeside(false); await Task.Delay(wait);
                }
                Check("hurrying through all that leaves the list as it was", (true, true, (Neatly.Core.Note?)null), (window.ListShown, window.Notes.Notes.Contains(openBefore) && !openBefore.IsTrashed, window.OpenNote));
                window.PutBeside(true); await Task.Delay(150);
                Check("showing it again opens a note", (true, true, true), (window.ListShown, window.NoteShown, window.OpenNote != null));
                choices.Cards = CardLayout.Two; window.LayOut();

                string Accent() => ((Microsoft.UI.Xaml.Media.SolidColorBrush)Palette.Theme("AccentFillColorDefaultBrush", dark: false)!).Color.ToString();
                var teal = Accent(); var text = e.Text;
                foreach (var theme in Themes.All) { choices.Colours = theme; window.ApplyColours(); await Task.Delay(60); }
                Check("changing theme keeps the text", text, e.Text);
                choices.Colours = Themes.Find("Ember"); window.ApplyColours();
                Check("and changes Windows' own accent colour", true, Accent() != teal);
                choices.TextSize = 130; window.ApplyTextSize(); await Settle();
                Check("larger text keeps the text", text, e.Text);
                choices.NoteColour = "mint"; window.New(false); await Task.Delay(100);
                Check("new notes start in the chosen colour", "mint", window.OpenNote!.Color);
                choices.TrashDays = 7; window.ApplyTrashDays();
                window.ShowSettings(true); await Task.Delay(150);
                Check("a note isn't saved just for having a colour", false, window.OpenNote is { IsBlank: false });
                window.ShowSettings(false);
                window.RequestClose(); await Task.Delay(300);
                window = Start(folder); e = window.TextEditor; choices = window.Choices; await Task.Delay(300);
                Check("settings are remembered", ("Ember", 130, "mint", 7, 7), (choices.Colours.Key, choices.TextSize, choices.NoteColour, choices.TrashDays, window.Notes!.TrashDays));
                choices.Colours = Themes.All[0]; choices.TextSize = 100; choices.NoteColour = "default"; window.ApplyColours(); window.ApplyTextSize();
                Check("and the first theme comes back exactly", teal, Accent());
            }

            async Task Large()
            {
                // A year-long journal: styling must keep up with typing.
                window.New(false); await Task.Delay(100);
                var big = string.Concat(Enumerable.Repeat("## Day\n- **bold** item with ==high== and [[Link]]\nPlain line of text here, see a.com.\n", 2000));
                var clock = Stopwatch.StartNew();
                Check($"long note ({big.Length} characters) loads", true, e.Load(big));
                log.WriteLine($"     load {clock.ElapsedMilliseconds} ms");
                await At(big.Length / 2, big.Length / 2);
                var mid = e.Value.Start; clock.Restart();
                for (var i = 1; i <= 20; i++)
                {
                    e.Box.Document.Selection.TypeText("z");
                    while (e.Value.Text.Length < big.Length + i && clock.ElapsedMilliseconds < 20_000) await Task.Delay(1);
                }
                log.WriteLine($"     type in the middle {clock.ElapsedMilliseconds / 20.0} ms per key");
                await Task.Delay(300);
                Check("long note edit is exact", big.Insert(mid, new string('z', 20)), e.Text);

                // Thousands of notes: the list must keep up too.
                var many = new System.Text.Json.Nodes.JsonArray();
                for (var i = 0; i < 5000; i++) many.Add(new System.Text.Json.Nodes.JsonObject { ["title"] = $"Note {i}", ["content"] = $"Line one of **note** {i}\nand some more words", ["updatedAt"] = 1_700_000_000_000 + i, ["createdAt"] = 1_700_000_000_000 + i });
                var crowd = Backup.Load(Encoding.UTF8.GetBytes(new System.Text.Json.Nodes.JsonObject { ["app"] = "neatly", ["notes"] = many }.ToJsonString()));
                clock.Restart(); window.Import(crowd);
                log.WriteLine($"     restore 5000 notes {clock.ElapsedMilliseconds} ms"); await Task.Delay(500);
                clock.Restart(); window.SearchBox.Text = "note 4999"; await Task.Delay(1);
                while (window.Rows.Count > 2 && clock.ElapsedMilliseconds < 20_000) await Task.Delay(1);
                log.WriteLine($"     search them {clock.ElapsedMilliseconds} ms");
                clock.Restart(); window.SearchBox.Text = ""; while (window.Rows.Count < 5000 && clock.ElapsedMilliseconds < 20_000) await Task.Delay(1);
                log.WriteLine($"     clear the search {clock.ElapsedMilliseconds} ms");
                window.NoteTitle.Text = "Quick"; await Settle(); clock.Restart(); window.SaveNow();
                log.WriteLine($"     save one note {clock.ElapsedMilliseconds} ms");
                window.NoteTitle.Text = "Quicker"; await Settle(); clock.Restart(); window.SaveNow();
                log.WriteLine($"     save it again {clock.ElapsedMilliseconds} ms");
                window.RequestClose(); await Task.Delay(100);
                clock.Restart(); window = Start(folders[^1]);
                log.WriteLine($"     open the app with them {clock.ElapsedMilliseconds} ms"); await Task.Delay(300); for (var i = 0; i < 100 && !window.ListReady; i++) await Task.Delay(50);
                Check("all of them are there", true, window.Notes!.Notes.Count > 5000);

                // Only the cards near where you are exist, and there are more as you go.
                var held = window.Held; window.ScrollList(1e6); for (var i = 0; i < 30 && window.Held <= held; i++) await Task.Delay(100);
                Check("the list starts small and grows as you scroll", (true, true), (held < 120, window.Held > held));
                var far = window.Scrolled; for (var i = 0; i < 10; i++) { window.ScrollList(1e6); await Task.Delay(60); }
                Check("and keeps going", true, window.Scrolled > far); log.WriteLine($"     {held} cards at first, then {window.Held}");
                clock.Restart(); window.LayOut(); window.SaveNow(); window.List.UpdateLayout(); log.WriteLine($"     lay those out {clock.ElapsedMilliseconds} ms");
                window.ScrollList(-1e7); await Task.Delay(200);

                // As the window grows and shrinks, the cards fill the columns there's room for.
                async Task<bool> Fills(int width)
                {
                    var by = window.Content.XamlRoot.RasterizationScale; window.AppWindow.Resize(new((int)(width * by), (int)(700 * by))); await Task.Delay(200);
                    for (var i = 0; i < 13 && window.Across != window.Columns; i++) await Task.Delay(100); // A big change takes a moment.
                    return window.Across == window.Columns;
                }
                var gaps = new List<int>();
                window.Open(window.Notes.Notes.First(n => n.Title == "Note 7")); // The long one takes seconds to fit to each width.
                window.Choices.Cards = CardLayout.Two;
                foreach (var width in Enumerable.Range(0, 12).Select(i => 1200 + 3 * i).Prepend(1600).Prepend(860)) if (!await Fills(width)) gaps.Add(width);
                window.PutBeside(false); window.Choices.Cards = CardLayout.Fill; window.LayOut();
                foreach (var width in Enumerable.Range(0, 12).Select(i => 1200 + 3 * i)) if (!await Fills(width)) gaps.Add(width);
                var corner = window.Rows.First(r => window.Next(r.Note, VirtualKey.Right) != null).Note; var right = window.Next(corner, VirtualKey.Right);
                Check("the arrow keys go to the next card along, and back", (true, corner.Title), (right != null && right != corner, right == null ? null : window.Next(right, VirtualKey.Left)?.Title));
                Check("and down, and back up", corner, window.Next(corner, VirtualKey.Down) is { } below ? window.Next(below, VirtualKey.Up) : null);
                window.PutBeside(true);
                Check("the cards fill their columns at every width", "", string.Join(" ", gaps.Distinct()));
            }
        }
        catch (Exception ex) { failed++; log.WriteLine("FAIL " + ex); }
        foreach (var f in folders) try { Directory.Delete(f, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log.WriteLine($"     left behind: {f}"); }
        log.WriteLine(failed == 0 ? "ALL PASSED" : $"{failed} FAILED");
        log.Flush();
        Environment.Exit(failed == 0 ? 0 : 1);
    }
}
#endif
