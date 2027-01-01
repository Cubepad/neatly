using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.System;

namespace NeatlyApp;

/// <summary>Locked notes: a place of their own in the menu, which opens with Windows Hello. See NoteStore.Locked.cs.</summary>
public sealed partial class MainWindow
{
    private readonly NavigationViewItem _lockedItem = Item("Locked", "\uE72E");
    private readonly DispatcherTimer _lockTimer = new() { Interval = TimeSpan.FromSeconds(15) };
    private DateTimeOffset _lockedUsed;
    private bool _askingHello, _active, _hidden;

    /// <summary>How long locked notes stay open once you've left them.</summary>
    internal TimeSpan LockAfter { get; set; } = TimeSpan.FromMinutes(5);
    private nint Handle => WinRT.Interop.WindowNative.GetWindowHandle(this);
    private bool InLocked => _section == Section.Locked && _page == null;
    private bool IsOpenLocked => _note is { } n && Store.IsLocked(n);

    private void StartLocked()
    {
        _lockTimer.Tick += (_, _) => LookAtLock();
        Activated += (_, e) => _active = e.WindowActivationState != WindowActivationState.Deactivated;
        PcLock.Watch(Handle, () => ShutLocked());
    }

    // ---- Opening and shutting them ---------------------------------------------------------------

    /// <summary>Asks for your face, fingerprint or PIN if they're locked. False if they stay locked.</summary>
    internal async Task<bool> OpenLocked()
    {
        if (Store.IsVaultOpen) { _lockedUsed = DateTimeOffset.Now; return true; }
        if (_askingHello || _dialogOpen) return false;
        _askingHello = true;
        try
        {
            var first = !Store.HasVault;
            var (answer, secret) = await Hello.Ask(Store.Folder, afresh: first);
            switch (answer)
            {
                case HelloAnswer.No: return false;
                case HelloAnswer.NotSetUp:
                    if (await Ask("Set up Windows Hello first", "Locked notes open with your face, fingerprint or PIN. Add one in Windows Settings, then try again.", "Open Settings")) await Launcher.LaunchUriAsync(new("ms-settings:signinoptions"));
                    return false;
                case HelloAnswer.Broken: Say("Windows Hello isn\u2019t working right now. Try again in a moment."); return false;
            }
            string? code = null;
            if (answer == HelloAnswer.Gone && first) { Say("Windows Hello isn\u2019t working right now. Try again in a moment."); return false; }
            if (first) { if (!Try(() => code = Store.MakeVault(secret!))) return false; }
            else if ((answer == HelloAnswer.Gone || !Try(() => Store.OpenVault(secret!)) || !Store.IsVaultOpen) && !await Recover()) return false;
            _lockedUsed = DateTimeOffset.Now;
            _lockTimer.Start();
            BuildNav();
            Refresh(afresh: InLocked);
            if (code != null) await ShowCode(code);
            return true;
        }
        finally { _askingHello = false; }
    }

    /// <summary>Saves and locks them again. False if they have to stay open, because a change couldn't be saved.</summary>
    internal bool ShutLocked()
    {
        if (_store is not { IsVaultOpen: true }) return true;
        if (IsOpenLocked)
        {
            if (Pad != null) return false; // You're drawing. It locks once you've finished.
            CloseViewer();
            if (!Leave()) return false;
            Shut();
            ForgetPage();
        }
        StopPicking();
        if (!Try(Store.ShutVault)) return false;
        _lockTimer.Stop();
        Refresh(afresh: InLocked);
        return true;
    }

    /// <summary>The page is only hidden when a note's closed. This makes sure it doesn't still hold what a locked one said.</summary>
    private void ForgetPage()
    {
        _loading = true;
        TitleBox.Text = "";
        Editor.Load("", readOnly: true);
        Checklist.Children.Clear(); _itemRows.Clear(); _listed = null;
        _loading = false;
    }

    internal void LookAtLock()
    {
        if (!Store.IsVaultOpen) { _lockTimer.Stop(); return; }
        if (_active && InLocked && DateTimeOffset.Now - PcLock.Idle is var touched && touched > _lockedUsed) _lockedUsed = touched;
        if (DateTimeOffset.Now - _lockedUsed >= LockAfter && !_dialogOpen) ShutLocked();
    }

    /// <summary>For when Windows has thrown away its key, which it does if the PIN is reset.</summary>
    private async Task<bool> Recover()
    {
        string typed = "", error = "";
        while (true)
        {
            var box = new TextBox { Header = "Recovery code", PlaceholderText = "XXXXX-XXXXX-XXXXX-XXXXX-XXXXX", Text = typed, MaxLength = 60, FontFamily = new("Consolas") };
            var words = new TextBlock { Text = "Windows Hello can\u2019t open these any more. That happens when your PIN is reset. Type the recovery code you were given when you first locked a note.", TextWrapping = TextWrapping.Wrap };
            var wrong = new TextBlock { Text = error, Visibility = error.Length > 0 ? Visibility.Visible : Visibility.Collapsed, TextWrapping = TextWrapping.Wrap, Foreground = Themed("SystemFillColorCriticalBrush") };
            var dialog = new ContentDialog { Title = "Enter your recovery code", Content = new StackPanel { Spacing = 12, Children = { words, box, wrong } }, PrimaryButtonText = "Open", SecondaryButtonText = "I don\u2019t have it", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary };
            switch (await Show(dialog))
            {
                case ContentDialogResult.Secondary:
                    var count = Store.LockedCount;
                    if (!await Ask("Delete your locked notes?", $"Without the code, nobody can open {(count == 1 ? "your locked note" : $"your {count} locked notes")}. Deleting {(count == 1 ? "it" : "them")} lets you lock notes again. You can\u2019t undo this.", "Delete", ContentDialogButton.Close)) return false;
                    if (Try(Store.DropVault)) { Refresh(); Say("Locked notes deleted"); }
                    return false;
                case not ContentDialogResult.Primary: return false;
            }
            typed = box.Text;
            if (!Store.IsCode(typed)) { error = "That isn\u2019t the code. Check each letter and try again."; continue; }
            var (answer, secret) = await Hello.Ask(Store.Folder, afresh: true);
            if (answer == HelloAnswer.Yes) return Try(() => Store.RecoverVault(typed, secret!)) && Store.IsVaultOpen;
            if (answer != HelloAnswer.No) Say("Windows Hello isn\u2019t working right now. Try again in a moment.");
            return false;
        }
    }

    internal StackPanel CodeForm(string code)
    {
        var copy = new Button { Content = "Copy", VerticalAlignment = VerticalAlignment.Center };
        copy.Click += (_, _) =>
        {
            var data = new DataPackage(); data.SetText(code);
            Clipboard.SetContentWithOptions(data, new() { IsAllowedInHistory = false, IsRoamable = false }); // Not kept in Win+V or sent to other devices.
            copy.Content = "Copied";
        };
        var letters = new TextBlock { Text = code, FontFamily = new("Consolas"), FontSize = 15, IsTextSelectionEnabled = true, VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetName(letters, "Recovery code " + code);
        Grid.SetColumn(copy, 1);
        var row = new Grid
        {
            ColumnSpacing = 12, Padding = new(14, 10, 10, 10), Background = Themed("ChipBrush"), CornerRadius = (CornerRadius)Application.Current.Resources["ControlCornerRadius"],
            ColumnDefinitions = { new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } }, Children = { letters, copy },
        };
        return new() { Spacing = 14, Children = { new TextBlock { Text = "If your Windows PIN is ever reset, this code is the only way back into your locked notes. Write it down, or keep it in a password manager. Neatly can\u2019t show it again.", TextWrapping = TextWrapping.Wrap }, row } };
    }

    private Task ShowCode(string code) => Show(new() { Title = "Keep this recovery code", Content = CodeForm(code), PrimaryButtonText = "I\u2019ve kept it", DefaultButton = ContentDialogButton.Primary });

    private async void OnNewCode(object sender, RoutedEventArgs e)
    {
        if (!Store.IsVaultOpen || !await Ask("Make a new recovery code?", "The one you have now will stop working.", "Make a new one")) return;
        string code = "";
        if (Store.IsVaultOpen && Try(() => code = Store.ChangeCode())) await ShowCode(code);
    }

    private void OnLockNow(object sender, RoutedEventArgs e) => ShutLocked();
    private async void OnOpenLocked(object sender, RoutedEventArgs e) { if (await OpenLocked() && InLocked) OpenFirst(); }

    internal void GoToLocked() { Go(Section.Locked); BuildNav(); OpenFirst(); }

    // ---- Locking a note, and removing the lock ------------------------------------------------------

    private void OnLockNote(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        if (Store.IsLocked(note)) RemoveLock(note); else _ = LockNotes([note]);
    }

    internal async Task LockNotes(List<Note> notes)
    {
        SaveNow();
        bool Ready(Note n) => !Store.IsLocked(n) && Store.Has(n) && !n.IsTrashed && !n.IsBlank;
        if (!notes.Any(Ready)) { Say("Write something in this note first"); return; }
        if (_sync.On && !await Ask(notes.Count == 1 ? "Lock and stop syncing it?" : $"Lock and stop syncing {notes.Count} notes?",
            (notes.Count == 1 ? "Locked notes stay on this PC. It\u2019ll be removed from your other devices the next time they sync, and comes back there if you remove the lock." : "Locked notes stay on this PC. They\u2019ll be removed from your other devices the next time they sync, and come back there if you remove the lock."), "Lock")) return;
        if (!await OpenLocked()) return;
        foreach (var s in _smalls.Where(s => notes.Contains(s.Note)).ToList()) s.Shut();
        SaveNow();
        notes = [.. notes.Where(n => Ready(n) && !IsOut(n))]; // Something may have happened to them meanwhile.
        var (open, at) = (_note != null && notes.Contains(_note), Math.Max(0, _shown.FindIndex(r => r.Note == _note)));
        if (open) { if (!Leave()) return; Shut(); }
        var done = 0;
        var links = notes.SelectMany(n => RichText.Links(n.Content)).ToList();
        foreach (var n in notes) { if (Try(() => { if (Store.Lock(n, _sync.On)) done++; })) _rows.Remove(n); else break; }
        if (links.Count > 0) { Pages.Forget(links); foreach (var l in links) _seenPages.Remove(l); }
        StopPicking();
        Refresh();
        if (open) OpenAt(at);
        if (done == notes.Count) Say(done == 1 ? "Note locked. Find it under Locked." : $"{done} notes locked. Find them under Locked.", GoToLocked, "Show");
        else Say((notes.Count - done == 1 ? "1 note" : $"{notes.Count - done} notes") + $" couldn\u2019t be locked, because a photo {(_sync.On ? "hasn\u2019t arrived yet" : "can\u2019t be read")}");
    }

    internal void RemoveLock(Note note)
    {
        var (open, at) = (note == _note, Math.Max(0, _shown.FindIndex(r => r.Note == _note)));
        if (open) { if (!Leave()) return; Shut(); }
        var done = false;
        if (!Try(() => done = !Store.Has(note) || Store.Unlock(note))) return; // An empty one goes when it's left.
        _rows.Remove(note);
        Refresh();
        if (open) OpenAt(at);
        Say(done ? "Lock removed" : "A photo can\u2019t be read, so this note couldn\u2019t be unlocked", done && Store.Has(note) ? () => Reveal(note) : null, "Show");
    }

    // ---- What's shown -----------------------------------------------------------------------------

    /// <summary>Keeps the list's heading, its lock page and what screenshots can see up to date.</summary>
    private void ShowLocked(int count)
    {
        var (here, open) = (_section == Section.Locked && !Searching, Store.IsVaultOpen);
        LockedBanner.Visibility = here && open ? Visibility.Visible : Visibility.Collapsed;
        TypesRow.Visibility = Picking || here && !open ? Visibility.Collapsed : Visibility.Visible;
        ListEmptyButton.Visibility = here && !open ? Visibility.Visible : Visibility.Collapsed;
        ListEmptyButton.Content = Store.HasVault ? "Unlock" : "Set up";
        if (here && !open) SectionNote.Text = "Only on this PC";
        if (here && count == 0)
        {
            ListEmptyIcon.Glyph = "\uE72E";
            (ListEmptyTitle.Text, ListEmptyText.Text) = open ? ("Nothing locked yet", "Choose Lock in a note\u2019s \u22EF menu to move it here.")
                : ("Your private space", Store.HasVault ? "Locked notes open with Windows Hello: your face, fingerprint or PIN." : "Notes you lock are kept here, encrypted, and open with Windows Hello: your face, fingerprint or PIN.");
        }
        var hide = open && (InLocked || IsOpenLocked);
        if (hide != _hidden) PcLock.Hide(Handle, _hidden = hide);
    }

    internal bool IsHiddenFromScreenshots => _hidden;
    /// <summary>For the checks: what can't be done to the open note.</summary>
    internal IEnumerable<string> MissingActions() => ((ReadOnlySpan<(string, UIElement)>)[("Pin", PinButton), ("Archive", ArchiveButton), ("Duplicate", DuplicateButton), ("History", HistoryButton), ("Template", TemplateButton), ("Share", ShareButton), ("Float", FloatButton), ("Lock", LockButton)]).ToArray().Where(b => b.Item2.Visibility == Visibility.Collapsed).Select(b => b.Item1);
    internal bool LockPageShown => ListEmptyButton.Visibility == Visibility.Visible;
}
