using Microsoft.UI.Xaml;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>Notes in small windows of their own. See <see cref="SmallNote"/>.</summary>
public sealed partial class MainWindow
{
    private readonly List<SmallNote> _smalls = [];
    internal IReadOnlyList<SmallNote> Smalls => _smalls;
    internal int SmallCount => _smalls.Count;
    internal Style PlainBox => (Style)Root.Resources["PlainTextBox"];
    internal ElementTheme Mode => Root.RequestedTheme;
    internal bool Has(Note note) => _store != null && Store.Has(note);
    private bool IsOut(Note note) => _smalls.Any(s => s.Note == note);

    /// <summary>A new note in a small window, whichever app you're in.</summary>
    internal void QuickNote()
    {
        if (_store == null) return;
        // One that hasn't been written in yet will do.
        if (_smalls.FirstOrDefault(s => s.Note.IsBlank) is { } blank) { blank.ComeForward(); blank.FocusText(); return; }
        Note? note = null;
        if (!Try(() => { note = Store.Create(); if (_settings.NoteColour != "default") note.Color = _settings.NoteColour; })) return;
        Float(note!, 360, 320);
    }

    private void OnFloat(object sender, RoutedEventArgs e) { if (_note is { } note) KeepOnTop(note); }

    internal void KeepOnTop(Note note)
    {
        if (_smalls.Find(s => s.Note == note) is { } there) { there.ComeForward(); return; }
        SaveNow();
        if (note.IsBlank) { Say("Write something in this note first"); return; }
        if (Store.IsLocked(note)) return; // It would stay in sight after the others lock.
        if (note == _note) { Shut(); if (_note != null) return; } // It couldn't be saved.
        Float(note, 380, 420);
        Refresh();
    }

    private void Float(Note note, int width, int height)
    {
        var small = new SmallNote(this, note);
        _smalls.Add(small);
        small.Appear(width, height);
        small.DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, small.FocusText);
    }

    // ---- What a small window asks for ------------------------------------------------------------------

    internal void Forget(SmallNote small) { _smalls.Remove(small); DispatcherQueue.TryEnqueue(() => Refresh()); }
    internal void SaveFor(Note note) { if (Try(() => Store.Save(note))) Refresh(); }
    internal bool CloseFor(Note note, NoteVersion opened) => !Has(note) || Try(() => Store.Close(note, opened));

    /// <summary>Opens a small window's note here instead.</summary>
    internal void TakeBack(Note note)
    {
        if (note.IsBlank) { var made = note.IsChecklist; _smalls.Find(s => s.Note == note)?.Shut(); ComeForward(); New(made); return; }
        if (_smalls.Find(s => s.Note == note) is { } small && !small.Shut()) return;
        ComeForward();
        if (Belongs(note)) Open(note); else Reveal(note);
    }

    internal void FollowFrom(Note from, string text, int at)
    {
        if (NoteLinks.TitleAt(new(text, at)) is { } link)
        {
            if (Store.NoteTitled(link.Title) == from) return;
            ComeForward();
            OpenLinked(link.Title);
        }
        else if (RichText.LinkSpans(text).FirstOrDefault(l => at >= l.Start && at <= l.End).Url is { } url && Uri.TryCreate(url, UriKind.Absolute, out var page) && page.Scheme is "http" or "https") _ = Launcher.LaunchUriAsync(page);
    }

    /// <summary>Closes them all, saving their notes. False if one couldn't be saved.</summary>
    private bool ShutSmalls() => _smalls.ToList().All(s => s.Shut());

    // ---- The shortcut -----------------------------------------------------------------------------------

    /// <summary>Whether the shortcut from Settings works. Another app may be using it.</summary>
    internal bool QuickKeyWorks { get; private set; } = true;

    internal void UseQuickKey() => QuickKeyWorks = QuickKey.Set(WinRT.Interop.WindowNative.GetWindowHandle(this), _settings.QuickKey, () => DispatcherQueue.TryEnqueue(QuickNote));
}
