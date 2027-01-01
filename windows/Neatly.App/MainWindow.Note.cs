using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.System;

namespace NeatlyApp;

/// <summary>The open note. Changes save themselves a moment after you stop typing.</summary>
public sealed partial class MainWindow
{
    private readonly Dictionary<Fmt, AppBarToggleButton> _buttons = [];
    private readonly DispatcherTimer _saveTimer = new() { Interval = TimeSpan.FromMilliseconds(700) };
    private AppBarButton _undo = null!, _redo = null!;
    private Note? _note;
    private NoteVersion? _opened;
    private bool _loading;

    internal Note? OpenNote => _note;

    // ---- Opening, saving and leaving ---------------------------------------------------------

    internal void Open(Note note)
    {
        if (note == _note || _smalls.Find(s => s.Note == note) is { } small && !small.Shut() || !Has(note)) return;
        var (left, had) = (PlaceOf(_note), _note != null);
        if (!Leave()) { Refresh(); return; }
        CloseFind(stay: false); HideLinks();
        var card = _settings.NoteBeside || !ListShown || _page != null ? null : CardPlace(note);
        var hadTools = ToolRow.Visibility == Visibility.Visible;
        _loading = true;
        _note = note;
        _opened = NoteStore.Snapshot(note);
        Empty.Visibility = Visibility.Collapsed;
        Page.Visibility = NoteBar.Visibility = Visibility.Visible;
        BuildPhotos();
        TitleBox.Text = note.Title;
        TitleBox.IsReadOnly = note.IsTrashed;
        var text = !note.IsChecklist;
        Editor.Visibility = text ? Visibility.Visible : Visibility.Collapsed;
        ToolRow.Visibility = text && !note.IsTrashed ? Visibility.Visible : Visibility.Collapsed;
        ChecklistScroll.Visibility = text ? Visibility.Collapsed : Visibility.Visible;
        Info.IsOpen = false;
        if (!text) BuildChecklist(note);
        else if (!Editor.Load(note.Content, note.IsTrashed)) Tell(InfoBarSeverity.Warning, "This note has characters this editor can't show exactly, so it's read-only here.");
        _loading = false;
        LayOut();
        ShowState(blend: had); // A page that's only now appearing has its colour from the start.
        Refresh(); // An empty note we just left is gone.
        ShowOpening(card, !had, left >= 0 && PlaceOf(note) < left ? -1 : 1, !hadTools);
        ShowCard(NoteList.SelectedItem);
    }

    /// <summary>
    /// Lets sync change the notes, then shows what changed. If the open note is one of them, the cursor stays
    /// where it was as nearly as it can. Its undo steps go, because they'd undo the other device's change.
    /// </summary>
    internal void WhileMerging(Func<Neatly.Core.Sync.SyncReport> merge)
    {
        var note = _note;
        var untouched = note != null && _opened!.SameTextAs(NoteStore.Snapshot(note));
        var report = merge();
        if (report.LabelsChanged)
        {
            if (_section == Section.Label && Store.LabelById(_label!) == null) (_section, _label) = (Section.Notes, null);
            BuildNav();
        }
        SayConflicts(report);
        if (report.ChangedNotes.Count > 0) CheckReminders();
        if (report.ChangedNotes.Count == 0 && !report.LabelsChanged) return;
        if (note != null && report.ChangedNotes.Contains(note.Id))
        {
            if (!Store.Has(note)) { Shut(); Say("That note was deleted on another device"); }
            else ShowAgain(note, untouched);
        }
        Refresh();
    }

    private void SayConflicts(Neatly.Core.Sync.SyncReport report)
    {
        var also = report.Conflicts.DistinctBy(c => c.NoteId).ToList();
        if (also.Count == 1) Say($"{(also[0].NoteId == _note?.Id ? "This note" : "A note")} was also edited on {also[0].Device}. The other text is in Version history.",
            undo: also[0].NoteId == _note?.Id || Store.Notes.FirstOrDefault(n => n.Id == also[0].NoteId) is not { } other ? null : () => Reveal(other), button: "Open");
        else if (also.Count > 1) Say($"{also.Count} notes were also edited on another device. The other text is in each note's Version history.");
    }

    /// <summary>Goes to a note, wherever it is.</summary>
    private void Reveal(Note note)
    {
        if (!Store.Has(note) || !Leave()) return;
        Go(Home(note));
        BuildNav();
        Open(note);
    }

    private void ShowAgain(Note note, bool untouched)
    {
        if (untouched) _opened = NoteStore.Snapshot(note);
        _loading = true;
        BuildPhotos();
        if (TitleBox.Text != note.Title && LineEndings.Normalize(TitleBox.Text) != LineEndings.Normalize(note.Title))
        {
            var at = TitleBox.SelectionStart;
            TitleBox.Text = note.Title;
            TitleBox.SelectionStart = Math.Min(at, TitleBox.Text.Length);
        }
        TitleBox.IsReadOnly = note.IsTrashed;
        var text = !note.IsChecklist;
        Editor.Visibility = text ? Visibility.Visible : Visibility.Collapsed;
        ToolRow.Visibility = text && !note.IsTrashed ? Visibility.Visible : Visibility.Collapsed;
        ChecklistScroll.Visibility = text ? Visibility.Collapsed : Visibility.Visible;
        if (text) { if (Editor.Text != note.Content || Editor.Box.IsReadOnly != note.IsTrashed) Editor.Load(note.Content, note.IsTrashed, Editor.Cursor); }
        else { CloseFind(stay: false); BuildChecklist(note); }
        _loading = false;
        ShowFound();
        ShowState();
    }

    /// <summary>Windows reports typing a moment late, so this takes in the last of it before the note is saved or left.</summary>
    private void CatchUp()
    {
        if (_loading || _note is not { IsTrashed: false } note || !Store.Has(note)) return;
        if (note.IsChecklist) TakeInItems(); else Editor.CatchUp();
        OnTitleChanged(TitleBox, null!);
    }

    /// <summary>Saves the open note and lets go of it. False if it couldn't be saved, in which case it stays open.</summary>
    private bool Leave()
    {
        CatchUp();
        _saveTimer.Stop();
        if (_note is not { } note || _opened is not { } opened) return true;
        if (!Try(() => Store.Close(note, opened))) return false;
        (_note, _opened) = (null, null);
        return true;
    }

    private void Shut()
    {
        _saveTimer.Stop();
        if (_note != null && Store.Has(_note) && !Leave()) return;
        (_note, _opened) = (null, null);
        CloseFind(stay: false); HideLinks();
        if (_settings.NoteBeside || !Motion.On) Clear(); else _ = ClearLater();
        LayOut();
        Went();

        // The page is fading away, so it keeps looking like the note until it's gone.
        async Task ClearLater() { await Task.Delay(Motion.Arrive); if (_note == null) Clear(); }

        void Clear()
        {
            Page.Visibility = NoteBar.Visibility = ToolRow.Visibility = Visibility.Collapsed;
            BuildPhotos();
            if (Empty.Visibility == Visibility.Collapsed && _settings.NoteBeside) { Fan.Play(); Motion.Enter(EmptyTitle, 10); Motion.Fade(EmptyText); }
            Empty.Visibility = Visibility.Visible;
            Tint();
        }
    }

    private void Changed()
    {
        Status.Text = "Saving\u2026";
        if (_note?.IsChecklist == true) ShowProgress();
        _saveTimer.Stop(); _saveTimer.Start();
    }

    internal void SaveNow()
    {
        foreach (var s in _smalls.ToList()) s.Save();
        CatchUp();
        _saveTimer.Stop();
        if (_note is not { Dirty: true } note) { if (_note != null) ShowStatus(_note); return; } // Something else may have saved it.
        if (Try(() => Store.Save(note))) { Refresh(); ShowState(); }
        else Status.Text = "Not saved";
    }

    /// <summary>Updates the buttons and text around the open note.</summary>
    private void ShowState(bool blend = true)
    {
        if (_note is not { } n) return;
        void Show(UIElement e, bool on) => e.Visibility = on ? Visibility.Visible : Visibility.Collapsed;
        void Name(ICommandBarElement b, string name)
        {
            if (b is AppBarButton a) a.Label = name; else if (b is AppBarToggleButton t) t.Label = name;
            ToolTipService.SetToolTip((DependencyObject)b, name);
        }
        foreach (var e in (UIElement[])[PinButton, RemindButton, PhotoButton, ColorButton, LabelButton, ArchiveButton, DuplicateButton, HistoryButton, TemplateButton, SketchButton, ShareButton, FloatButton, LockButton, TurnButton]) Show(e, !n.IsTrashed);
        (TurnButton.Label, TurnIcon.Glyph) = n.IsChecklist ? ("Turn into text", "\uE8E4") : ("Turn into a checklist", "\uE9D5");
        // These would make copies that aren't locked, or show it elsewhere.
        var locked = Store.IsLocked(n);
        if (locked) foreach (var e in (UIElement[])[PinButton, ArchiveButton, DuplicateButton, HistoryButton, TemplateButton, ShareButton, FloatButton]) Show(e, false);
        LockButton.Label = locked ? "Remove lock" : "Lock";
        LockIcon.Glyph = locked ? "\uE785" : "\uE72E";
        Show(RestoreButton, n.IsTrashed);
        Show(FindButton, !n.IsChecklist);
        foreach (var e in (UIElement[])[SortItemsButton, UntickButton, ClearButton, ListSeparator]) Show(e, n.IsChecklist && !n.IsTrashed);
        Actions.OverflowButtonVisibility = n.IsTrashed ? CommandBarOverflowButtonVisibility.Collapsed : CommandBarOverflowButtonVisibility.Auto;
        PinButton.IsChecked = n.IsPinned;
        Name(PinButton, n.IsPinned ? "Unpin" : "Pin");
        Name(ArchiveButton, n.IsArchived ? "Unarchive" : "Archive");
        Name(DeleteButton, n.IsTrashed || locked ? "Delete forever" : "Move to trash");
        var labels = n.LabelIds.Select(Store.LabelById).OfType<Label>().Select(l => LabelChip.Of(l, Dark)).ToList();
        if (NoteLabels.ItemsSource is not List<LabelChip> was || !was.SequenceEqual(labels)) NoteLabels.ItemsSource = labels;
        ShowReminder(n);
        Show(NoteLabels, labels.Count > 0);
        Show(NoteMarks, labels.Count > 0 || n.ReminderAt != null);
        ShowProgress();
        ShowStatus(n);
        ShowBackLinks(n);
        ShowPreviews(n);
        Tint(blend);
    }

    private void ShowStatus(Note n)
    {
        var edited = "Edited " + Times.Relative(n.UpdatedAt);
        // Beside the notes there isn't always room for the whole sentence.
        Status.Text = n.IsTrashed ? "In the trash. Restore it to make changes." : n.Dirty && !n.IsBlank ? "Saving\u2026" : n.IsBlank ? "" : _narrowBar ? char.ToUpper(edited[7]) + edited[8..] : edited;
        ToolTipService.SetToolTip(Status, n.IsTrashed || n.IsBlank ? null : edited);
    }

    private bool _narrowBar;
    /// <summary>With little room, Archive goes under the three dots.</summary>
    private void OnNoteBarSize(object sender, SizeChangedEventArgs e)
    {
        var narrow = e.NewSize.Width < 560;
        if (narrow == _narrowBar) return;
        _narrowBar = narrow;
        if (narrow) { Actions.PrimaryCommands.Remove(ArchiveButton); Actions.SecondaryCommands.Insert(Actions.SecondaryCommands.IndexOf(DuplicateButton), ArchiveButton); }
        else { Actions.SecondaryCommands.Remove(ArchiveButton); Actions.PrimaryCommands.Insert(Actions.PrimaryCommands.IndexOf(RestoreButton), ArchiveButton); }
        if (_note != null) ShowStatus(_note);
    }

    private void ShowProgress()
    {
        var items = _note is { IsChecklist: true } n ? n.Items.Where(i => i.Text.Trim().Length > 0).ToList() : [];
        var done = items.Count(i => i.Checked);
        Progress.Visibility = items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        ProgressLine.Value = items.Count > 0 ? (double)done / items.Count : 0;
        UntickButton.IsEnabled = ClearButton.IsEnabled = done > 0;
        SortItemsButton.IsEnabled = items.Count > 1;
        ProgressText.Text = done == items.Count ? "Done!" : $"{done} of {items.Count} done";
    }

    private void OnPin(object sender, RoutedEventArgs e) { if (_note != null) { SetPinned(_note, !_note.IsPinned); Motion.Pop(PinIcon); } }
    private void OnArchive(object sender, RoutedEventArgs e) { if (_note != null) SetArchived(_note, !_note.IsArchived); }
    private void OnRestore(object sender, RoutedEventArgs e) { if (_note != null) Untrash(_note); }
    private void OnDuplicate(object sender, RoutedEventArgs e) { if (_note is { IsBlank: false }) Duplicate(_note); }
    private async void OnDelete(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        if (note.IsTrashed || Store.IsLocked(note)) await DeleteForever(note); else Trash(note);
    }

    // ---- Colour and labels -------------------------------------------------------------------

    private void OnColorsOpening(object? sender, object e)
    {
        if (_note is not { } note) return;
        ColorFlyout.Content = Dots(k => k == note.Color, key => { ColorFlyout.Hide(); Soak(note); Act(note, () => Store.SetColor(note, key)); });
    }

    private void OnLabelsOpening(object? sender, object e)
    {
        if (_note is { } note) LabelFlyout.Content = LabelTicks([note], change => Act(note, change));
    }

    /// <summary>A tick box for every label. With several notes, a label only some of them have is shown as half ticked.</summary>
    internal ScrollViewer LabelTicks(IReadOnlyList<Note> notes, Func<Action, bool> act)
    {
        var panel = new StackPanel { Width = 220 };
        var ticks = new Dictionary<string, CheckBox>();
        void Tick(Label label)
        {
            var have = notes.Count(n => n.LabelIds.Contains(label.Id));
            var c = ticks[label.Id] = new CheckBox { Content = LabelLook.Named(label, Dark), IsChecked = have == 0 ? false : have == notes.Count ? true : null };
            AutomationProperties.SetName(c, label.Name);
            c.Click += (_, _) =>
            {
                var on = notes.Any(n => !n.LabelIds.Contains(label.Id));
                act(() => Store.SetLabel(notes, label.Id, on));
                c.IsChecked = notes.All(n => n.LabelIds.Contains(label.Id));
            };
            panel.Children.Insert(ticks.Count - 1, c);
        }
        foreach (var label in Store.Labels) Tick(label);
        var box = new TextBox { PlaceholderText = "New label", MaxLength = 40, Margin = new(0, 4, 0, 0) };
        AutomationProperties.SetName(box, "New label");
        box.KeyDown += (_, k) =>
        {
            if (k.Key != VirtualKey.Enter || string.IsNullOrWhiteSpace(box.Text)) return;
            k.Handled = true;
            Label? label = null;
            if (!act(() => { label = Store.AddLabel(box.Text); Store.SetLabel(notes, label.Id, true); })) return;
            if (ticks.TryGetValue(label!.Id, out var c)) c.IsChecked = true;
            else { Tick(label); BuildNav(); }
            box.Text = "";
        };
        panel.Children.Add(box);
        return new() { Content = panel, MaxHeight = 360 };
    }

    // ---- Earlier versions --------------------------------------------------------------------

    /// <summary>Presses it in the three dots' menu, as a person would.</summary>
    internal async Task PressHistory()
    {
        Actions.IsOpen = true;
        await Task.Delay(600);
        ((Microsoft.UI.Xaml.Automation.Provider.IInvokeProvider)new Microsoft.UI.Xaml.Automation.Peers.AppBarButtonAutomationPeer(HistoryButton)).Invoke();
    }

    private async void OnHistory(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        SaveNow();
        var versions = Store.Versions(note);
        if (versions.Count == 0) { Say("No earlier versions yet. One is kept each time you edit and leave a note."); return; }
        var list = new ListView { Width = 180, Height = 320 };
        foreach (var v in versions) list.Items.Add(new ListViewItem { Content = new TextBlock { Text = Times.Relative(v.SavedAt) + (v.IsConflict ? $"\nWritten on {v.From}" : ""), TextWrapping = TextWrapping.Wrap, Margin = new(0, 6, 0, 6) }, Tag = v });
        AutomationProperties.SetName(list, "Versions");
        var title = new TextBlock { Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"], TextWrapping = TextWrapping.Wrap };
        var body = new TextBlock { TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true };
        var preview = new ScrollViewer { Width = 300, Height = 320, Content = new StackPanel { Spacing = 8, Children = { title, body } } };
        NoteVersion? chosen = null;
        list.SelectionChanged += (_, _) =>
        {
            if ((list.SelectedItem as ListViewItem)?.Tag is not NoteVersion v) return;
            chosen = v;
            title.Text = v.Title.Length > 0 ? v.Title : "Untitled";
            body.Text = v.IsChecklist ? string.Join('\n', v.ItemTexts.Select(t => "\u2022 " + t)) : RichText.Strip(v.Content);
        };
        list.SelectedIndex = 0;
        var dialog = new ContentDialog { Title = "Version history", Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 16, Children = { list, preview } }, PrimaryButtonText = "Restore", CloseButtonText = "Cancel" };
        if (await Show(dialog) == ContentDialogResult.Primary && chosen != null) RestoreVersion(note, chosen);
    }

    internal void RestoreVersion(Note note, NoteVersion version)
    {
        if (Rewrite(note, () => note.Restore(version))) Say("Earlier version restored");
    }

    /// <summary>Changes all of the open note at once, and shows it afresh. What it said before goes in its history.</summary>
    private bool Rewrite(Note note, Action change)
    {
        // Leaving puts what's there now in the history first. It would delete an empty note, so stay in those.
        CatchUp();
        var before = note.IsBlank && note == _note ? _opened! : NoteStore.Snapshot(note);
        if (!note.IsBlank && !Leave()) return false;
        change();
        var saved = note.IsBlank || Try(() => Store.Close(note, before));
        (_note, _opened) = (null, null);
        Open(note);
        return saved;
    }

    private void OnTurn(object sender, RoutedEventArgs e)
    {
        if (_note is not { IsTrashed: false } note) return;
        SaveNow();
        var (before, blank) = (NoteStore.Snapshot(note), note.IsBlank);
        if (!Rewrite(note, note.IsChecklist ? note.TurnIntoText : note.TurnIntoList) || blank) return;
        Say(note.IsChecklist ? "Turned into a checklist" : "Turned into text", undo: () =>
        {
            if (!Store.Has(note) || note.IsTrashed) return;
            if (note == _note) { Rewrite(note, () => note.Restore(before)); return; }
            note.Restore(before);
            if (Try(() => Store.Save(note))) Refresh();
        });
    }

    // ---- Formatting buttons ------------------------------------------------------------------

    private void BuildTools()
    {
        const string Text = "Segoe UI Variable";
        void Add(Fmt fmt, string glyph, string name, string font = "Segoe Fluent Icons")
        {
            var b = new AppBarToggleButton { Icon = new FontIcon { Glyph = glyph, FontFamily = new(font), FontSize = 16, FontWeight = font == Text ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal }, Label = name };
            ToolTipService.SetToolTip(b, name);
            b.Click += (_, _) => { Editor.Toggle(fmt); UpdateTools(); };
            _buttons[fmt] = b;
            Tools.PrimaryCommands.Add(b);
        }
        Add(Fmt.Bold, "\uE8DD", "Bold (Ctrl+B)");
        Add(Fmt.Italic, "\uE8DB", "Italic (Ctrl+I)");
        Add(Fmt.Underline, "\uE8DC", "Underline (Ctrl+U)");
        Add(Fmt.Strike, "\uEDE0", "Strikethrough");
        Add(Fmt.Highlight, "\uE7E6", "Highlight");
        Add(Fmt.Code, "\uE943", "Code");
        var link = new AppBarButton { Icon = new FontIcon { Glyph = "\uE71B", FontSize = 16 }, Label = "Link to a note (Ctrl+K)" };
        ToolTipService.SetToolTip(link, link.Label);
        link.Click += (_, _) => Editor.Press(VirtualKey.K, ctrl: true);
        Tools.PrimaryCommands.Add(link);
        Tools.PrimaryCommands.Add(new AppBarSeparator());
        Add(Fmt.Heading, "H1", "Heading", Text);
        Add(Fmt.Subheading, "H2", "Subheading", Text);
        Add(Fmt.Bullet, "\uE8FD", "Bullet list");
        Add(Fmt.Numbered, "1.", "Numbered list", Text);
        Add(Fmt.Quote, "\uE9B2", "Quote");
        Tools.PrimaryCommands.Add(new AppBarSeparator());
        _undo = new() { Icon = new SymbolIcon(Symbol.Undo), Label = "Undo (Ctrl+Z)" };
        _redo = new() { Icon = new SymbolIcon(Symbol.Redo), Label = "Redo (Ctrl+Y)" };
        _undo.Click += (_, _) => Editor.Undo();
        _redo.Click += (_, _) => Editor.Redo();
        Tools.PrimaryCommands.Add(_undo);
        Tools.PrimaryCommands.Add(_redo);
    }

    private void UpdateTools()
    {
        var active = Editor.Active;
        foreach (var (fmt, b) in _buttons) b.IsChecked = active.Contains(fmt);
        _undo.IsEnabled = Editor.CanUndo;
        _redo.IsEnabled = Editor.CanRedo;
    }

    // ---- Title -------------------------------------------------------------------------------

    /// <summary>What a text box holds, given what was put in it. Text boxes change line endings; that isn't an edit.</summary>
    internal static string Typed(TextBox box, string was) =>
        LineEndings.Normalize(box.Text) is var now && now == LineEndings.Normalize(was) ? was : LineEndings.Splice(was, now);

    private void OnTitleChanged(object sender, TextChangedEventArgs e)
    {
        // Compare first: TextBox raises this after loading a note too.
        if (_loading || _note == null || _note.IsTrashed || Typed(TitleBox, _note.Title) is var now && now == _note.Title) return;
        _note.Title = now;
        Changed();
    }

    private void OnTitleKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != VirtualKey.Enter || _note == null) return;
        e.Handled = true;
        if (!_note.IsChecklist) Editor.FocusText();
        else if (ItemRows.FirstOrDefault(r => !r.Item.Checked) is { } first) first.Box.Focus(FocusState.Programmatic);
        else AddItem(_note, null);
    }
}
