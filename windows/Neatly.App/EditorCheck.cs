#if DEBUG
using System.Diagnostics;
using System.Text;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>
/// Drives the real text box and writes a report: Neatly.exe --check notes.json report.txt
/// This covers what unit tests can't: whether Windows' text box really keeps Neatly's text intact.
/// </summary>
internal static class EditorCheck
{
    public static async Task Run(MainWindow window, string file, string report)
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
        var e = window.TextEditor;
        async Task Settle() { await Task.Delay(30); }
        async Task Type(string s)
        {
            foreach (var c in s) { e.Box.Document.Selection.TypeText(c == '\n' ? "\r" : c.ToString()); await Settle(); }
        }
        async Task At(int start, int end) { e.Box.Document.Selection.SetRange(start, end); await Settle(); }

        try
        {
            var backup = Backup.Load(File.ReadAllBytes(file));
            window.Show(backup);
            await Task.Delay(500);
            var original = backup.Save();
            for (var i = 0; i < window.List.Items.Count; i++) { window.List.SelectedIndex = i; await Task.Delay(100); }
            Check("viewing every note changes nothing", Encoding.UTF8.GetString(original), Encoding.UTF8.GetString(backup.Save()));

            window.List.SelectedIndex = 0; await Task.Delay(200);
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

            // Edit through the window, save to disk and open the result.
            // Start afresh: the steps above wrote their test text into the open note.
            backup = Backup.Load(File.ReadAllBytes(file)); window.Show(backup); await Task.Delay(100);
            window.List.SelectedIndex = 1; await Task.Delay(100);
            window.List.SelectedIndex = 0; await Task.Delay(100);
            window.NoteTitle.Text = "New title"; await At(2, 2); await Type("Our ");
            foreach (var theme in (ElementTheme[])[ElementTheme.Light, ElementTheme.Dark])
            {
                ((FrameworkElement)window.Content).RequestedTheme = theme; await Task.Delay(150);
                Check($"{theme} theme keeps the text", true, e.Text.StartsWith("# Our Plan\n", StringComparison.Ordinal));
            }
            var saved = Path.Combine(Path.GetDirectoryName(report)!, "saved.neatly");
            await Task.Run(() => MainWindow.Write(backup, saved, "sample-password"));
            var before = Backup.Load(File.ReadAllBytes(file)); var after = Backup.Load(File.ReadAllBytes(saved), "sample-password");
            File.Delete(saved);
            Check("saved title", "New title", after.Notes[0].Title);
            Check("saved text", "# Our " + before.Notes[0].Content[2..], after.Notes[0].Content);
            Check("other notes are untouched", string.Join("|", before.Notes.Skip(1).Select(n => n.Content + n.Title)), string.Join("|", after.Notes.Skip(1).Select(n => n.Content + n.Title)));

            // A year-long journal: styling must keep up with typing.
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
        }
        catch (Exception ex) { failed++; log.WriteLine("FAIL " + ex); }
        log.WriteLine(failed == 0 ? "ALL PASSED" : $"{failed} FAILED");
        log.Flush();
        Environment.Exit(failed == 0 ? 0 : 1);
    }
}
#endif
