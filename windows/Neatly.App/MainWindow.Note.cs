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
        if (note == _note) return;
        var (left, had) = (PlaceOf(_note), _note != null);
        if (!Leave()) { Refresh(); return; }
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
        if (report.ChangedNotes.Count == 0 && !report.LabelsChanged) return;
        if (note != null && report.ChangedNotes.Contains(note.Id))
        {
            if (!Store.Notes.Contains(note)) { Shut(); Say("That note was deleted on another device"); }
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
        if (!Store.Notes.Contains(note) || !Leave()) return;
        Go(note.IsTrashed ? Section.Trash : note.IsArchived ? Section.Archive : Section.Notes);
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
        else
        {
            // The items have been replaced, so the rows have to be too.
            var focused = Checklist.Children.OfType<Grid>().FirstOrDefault(r => r.Children.Contains(FocusManager.GetFocusedElement(Root.XamlRoot) as UIElement))?.Tag as string;
            BuildChecklist(note, focused);
        }
        _loading = false;
        ShowState();
    }

    /// <summary>Windows reports typing a moment late, so this takes in the last of it before the note is saved or left.</summary>
    private void CatchUp()
    {
        if (_loading || _note is not { IsTrashed: false } note || !Store.Notes.Contains(note)) return;
        if (!note.IsChecklist) Editor.CatchUp();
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
        if (_note != null && Store.Notes.Contains(_note) && !Leave()) return;
        (_note, _opened) = (null, null);
        if (_settings.NoteBeside || !Motion.On) Clear(); else _ = ClearLater();
        LayOut();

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
        CatchUp();
        _saveTimer.Stop();
        if (_note is not { Dirty: true } note) return;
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
        foreach (var e in (UIElement[])[PinButton, PhotoButton, ColorButton, LabelButton, ArchiveButton, DuplicateButton, HistoryButton]) Show(e, !n.IsTrashed);
        Show(RestoreButton, n.IsTrashed);
        Actions.OverflowButtonVisibility = n.IsTrashed ? CommandBarOverflowButtonVisibility.Collapsed : CommandBarOverflowButtonVisibility.Auto;
        PinButton.IsChecked = n.IsPinned;
        Name(PinButton, n.IsPinned ? "Unpin" : "Pin");
        Name(ArchiveButton, n.IsArchived ? "Unarchive" : "Archive");
        Name(DeleteButton, n.IsTrashed ? "Delete forever" : "Move to trash");
        var labels = n.LabelIds.Select(l => Store.LabelById(l)?.Name).OfType<string>().ToList();
        NoteLabels.ItemsSource = labels;
        Show(NoteLabels, labels.Count > 0);
        ShowProgress();
        Status.Text = n.IsTrashed ? "In the trash. Restore it to make changes." : n.Dirty && !n.IsBlank ? "Saving\u2026" : n.IsBlank ? "" : "Edited " + Times.Relative(n.UpdatedAt);
        Tint(blend);
    }

    private void ShowProgress()
    {
        var items = _note is { IsChecklist: true } n ? n.Items.Where(i => i.Text.Trim().Length > 0).ToList() : [];
        var done = items.Count(i => i.Checked);
        Progress.Visibility = items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        ProgressLine.Value = items.Count > 0 ? (double)done / items.Count : 0;
        ProgressText.Text = done == items.Count ? "Done!" : $"{done} of {items.Count} done";
    }

    private void OnPin(object sender, RoutedEventArgs e) { if (_note != null) { SetPinned(_note, !_note.IsPinned); Motion.Pop(PinIcon); } }
    private void OnArchive(object sender, RoutedEventArgs e) { if (_note != null) SetArchived(_note, !_note.IsArchived); }
    private void OnRestore(object sender, RoutedEventArgs e) { if (_note != null) Untrash(_note); }
    private void OnDuplicate(object sender, RoutedEventArgs e) { if (_note is { IsBlank: false }) Duplicate(_note); }
    private async void OnDelete(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        if (note.IsTrashed) await DeleteForever(note); else Trash(note);
    }

    // ---- Colour and labels -------------------------------------------------------------------

    private void OnColorsOpening(object? sender, object e)
    {
        if (_note is not { } note) return;
        var grid = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, MaximumRowsOrColumns = 5, ItemWidth = 44, ItemHeight = 44 };
        foreach (var (key, name, _, _) in Palette.Colors)
        {
            var on = note.Color == key;
            var dot = new Grid { Width = 28, Height = 28, Children = { new Ellipse { Fill = Palette.Brush(key, Dark) ?? Themed("ControlFillColorDefaultBrush"), Stroke = Themed(on ? "AccentFillColorDefaultBrush" : "ControlStrongStrokeColorDefaultBrush"), StrokeThickness = on ? 2 : 1 } } };
            if (on) dot.Children.Add(new FontIcon { Glyph = "\uE73E", FontSize = 14 });
            var b = new Button { Content = dot, Width = 40, Height = 40, Padding = new(0), Style = (Style)Application.Current.Resources["SubtleButtonStyle"] };
            ToolTipService.SetToolTip(b, name);
            AutomationProperties.SetName(b, on ? name + ", selected" : name);
            b.Click += (_, _) => { ColorFlyout.Hide(); Soak(note); Act(note, () => Store.SetColor(note, key)); };
            grid.Children.Add(b);
        }
        ColorFlyout.Content = grid;
    }

    private void OnLabelsOpening(object? sender, object e)
    {
        if (_note is not { } note) return;
        var panel = new StackPanel { Width = 220 };
        void Tick(Label label, bool added)
        {
            var c = new CheckBox { Content = new TextBlock { Text = label.Name, TextTrimming = TextTrimming.CharacterEllipsis }, IsChecked = note.LabelIds.Contains(label.Id) };
            AutomationProperties.SetName(c, label.Name);
            c.Click += (_, _) => Act(note, () => Store.SetLabel(note, label.Id, c.IsChecked == true));
            panel.Children.Insert(added ? panel.Children.Count - 1 : panel.Children.Count, c);
        }
        foreach (var label in Store.Labels) Tick(label, false);
        var box = new TextBox { PlaceholderText = "New label", MaxLength = 40, Margin = new(0, 4, 0, 0) };
        AutomationProperties.SetName(box, "New label");
        box.KeyDown += (_, k) =>
        {
            if (k.Key != VirtualKey.Enter || string.IsNullOrWhiteSpace(box.Text)) return;
            k.Handled = true;
            var isNew = Store.FindLabel(box.Text) == null;
            Label? label = null;
            if (!Act(note, () => { label = Store.AddLabel(box.Text); Store.SetLabel(note, label.Id, true); })) return;
            if (isNew) { Tick(label!, true); BuildNav(); }
            else foreach (var c in panel.Children.OfType<CheckBox>()) if (AutomationProperties.GetName(c) == label!.Name) c.IsChecked = true;
            box.Text = "";
        };
        panel.Children.Add(box);
        LabelFlyout.Content = new ScrollViewer { Content = panel, MaxHeight = 360 };
    }

    // ---- Earlier versions --------------------------------------------------------------------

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
        // Leaving puts what's there now in the history first. It would delete an empty note, so stay in those.
        var before = note.IsBlank && note == _note ? _opened! : NoteStore.Snapshot(note);
        if (!note.IsBlank && !Leave()) return;
        note.Restore(version);
        if (Try(() => Store.Close(note, before))) Say("Earlier version restored");
        (_note, _opened) = (null, null);
        Open(note);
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
    private static string Typed(TextBox box, string was) =>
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
        else if (_note.Items.Count == 0) AddItem(_note, 0, 0);
        else (Checklist.Children.OfType<Grid>().FirstOrDefault()?.Children[1] as TextBox)?.Focus(FocusState.Programmatic);
    }

    // ---- Checklists --------------------------------------------------------------------------

    private static bool AllDone(Note note) => note.Items.Where(i => i.Text.Trim().Length > 0).ToList() is { Count: > 0 } written && written.All(i => i.Checked);

    private void AddItem(Note note, int index, int indent, string text = "")
    {
        var added = note.InsertItem(index, indent);
        if (text.Length > 0) added.Text = text;
        Changed();
        BuildChecklist(note, added.Id);
    }

    /// <summary>What's after the cursor goes to an item of its own.</summary>
    internal void SplitItem(Note note, int index, TextBox box)
    {
        var item = note.Items[index];
        var (before, after) = (box.Text[..box.SelectionStart], box.Text[(box.SelectionStart + box.SelectionLength)..]);
        if (after.Length == 0 && box.SelectionLength == 0) { item.Text = Typed(box, item.Text); AddItem(note, index + 1, item.Indent); return; }
        item.Text = box.Text = before; // The box too, because it may still have typing to report.
        var added = note.InsertItem(index + 1, item.Indent);
        added.Text = after;
        Changed();
        BuildChecklist(note, added.Id, 0);
    }

    /// <summary>Joins an item to the end of the one above it. An empty first item just goes.</summary>
    internal void JoinItem(Note note, int index, TextBox box)
    {
        var (items, item) = (note.Items, note.Items[index]);
        var into = items[index > 0 ? index - 1 : 1];
        var at = index > 0 ? into.Text.Length : 0;
        if (index > 0) into.Text += box.Text;
        note.RemoveItem(item);
        Changed();
        BuildChecklist(note, into.Id, at);
    }

    internal TextBox? ItemBox(int index) => index < 0 ? null : (Checklist.Children.ElementAtOrDefault(index) as Grid)?.Children[1] as TextBox;

    /// <summary>Whether the cursor is on the first or last line of a box, so an arrow key would leave it.</summary>
    private static bool OnEdge(TextBox box, bool top)
    {
        if (box.Text.Length == 0) return true;
        double Y(int i) => box.GetRectFromCharacterIndex(Math.Clamp(i, 0, box.Text.Length - 1), i >= box.Text.Length).Y;
        return Math.Abs(Y(box.SelectionStart + box.SelectionLength) - Y(top ? 0 : box.Text.Length)) < 2;
    }

    private Note? _listed;

    /// <param name="cursor">Where in the focused item the cursor goes, or null for its end.</param>
    private void BuildChecklist(Note note, string? focus = null, int? cursor = null)
    {
        // When a line is added or taken away, the others make room for it.
        var before = note == _listed ? Checklist.Children.OfType<Grid>().ToDictionary(r => (string)r.Tag, r => r.ActualOffset.Y) : null;
        _listed = note;
        BuildItems(note, focus, cursor);
        if (before == null) return;
        Checklist.UpdateLayout();
        foreach (var row in Checklist.Children.OfType<Grid>())
            if (!before.TryGetValue((string)row.Tag, out var was)) Motion.Enter(row, -10);
            else if (Math.Abs(was - row.ActualOffset.Y) > 1) Motion.Glide(row, 0, was - row.ActualOffset.Y);
    }

    private void BuildItems(Note note, string? focus, int? cursor)
    {
        Checklist.Children.Clear();
        var items = note.Items;
        for (var n = 0; n < items.Count; n++)
        {
            var (item, index) = (items[n], n);
            var check = new CheckBox { Padding = new(8, 6, 0, 0), IsChecked = item.Checked, IsEnabled = !note.IsTrashed, MinWidth = 0, Margin = new(item.Indent * 28, 0, 0, 0), VerticalAlignment = VerticalAlignment.Top };
            var box = new TextBox { Text = item.Text, IsReadOnly = note.IsTrashed, PlaceholderText = "List item", Style = (Style)Root.Resources["PlainTextBox"], FontSize = 16 * _settings.TextSize / 100.0, Opacity = item.Checked ? 0.55 : 1, OpacityTransition = new() };
            AutomationProperties.SetName(box, "List item");
            AutomationProperties.SetName(check, item.Text.Length > 0 ? item.Text : "List item");
            check.Click += (_, _) =>
            {
                var had = AllDone(note);
                note.Tick(item, check.IsChecked == true);
                foreach (var (row, i) in Checklist.Children.OfType<Grid>().Zip(items))
                {
                    ((CheckBox)row.Children[0]).IsChecked = i.Checked; // Its sub-items may have been ticked with it.
                    ((TextBox)row.Children[1]).Opacity = i.Checked ? 0.55 : 1;
                }
                Changed();
                if (!had && AllDone(note)) { Celebrate(check); Motion.Pop(ProgressText); }
            };
            box.TextChanged += (_, _) =>
            {
                if (note.IsTrashed || Typed(box, item.Text) is var now && now == item.Text) return;
                item.Text = now;
                AutomationProperties.SetName(check, now.Length > 0 ? now : "List item");
                Changed();
            };
            box.Paste += async (_, e) =>
            {
                // Several lines become several items.
                e.Handled = true;
                try
                {
                    var data = Clipboard.GetContent();
                    if (note.IsTrashed || !data.Contains(StandardDataFormats.Text)) return;
                    var lines = LineEndings.Normalize(await data.GetTextAsync()).Split('\n').Where(l => l.Trim().Length > 0).ToList();
                    if (lines.Count == 0 || note != _note) return;
                    box.SelectedText = lines[0];
                    box.Select(box.SelectionStart + box.SelectionLength, 0);
                    if (lines.Count == 1) return;
                    item.Text = Typed(box, item.Text);
                    var last = item;
                    for (var i = 1; i < lines.Count; i++) (last = note.InsertItem(index + i, item.Indent)).Text = lines[i];
                    Changed(); BuildChecklist(note, last.Id);
                }
                catch (Exception ex) when (ex is System.Runtime.InteropServices.COMException or UnauthorizedAccessException) { /* Another app is using the clipboard. */ }
            };
            box.PreviewKeyDown += (_, e) =>
            {
                if (note.IsTrashed) return;
                if (e.Key == VirtualKey.Enter)
                {
                    e.Handled = true;
                    SplitItem(note, index, box);
                }
                else if (e.Key == VirtualKey.Back && box.SelectionStart == 0 && box.SelectionLength == 0 && items.Count > 1 && (index > 0 || box.Text.Length == 0))
                {
                    e.Handled = true;
                    JoinItem(note, index, box);
                }
                else if (e.Key is VirtualKey.Up or VirtualKey.Down && ItemBox(index + (e.Key == VirtualKey.Up ? -1 : 1)) is { } next && OnEdge(box, e.Key == VirtualKey.Up))
                {
                    e.Handled = true;
                    next.Focus(FocusState.Programmatic);
                    next.SelectionStart = Math.Min(box.SelectionStart, next.Text.Length);
                }
            };
            var row = new Grid { Tag = item.Id, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } } };
            Grid.SetColumn(box, 1);
            row.Children.Add(check); row.Children.Add(box);
            Checklist.Children.Add(row);
            if (item.Id == focus) box.Loaded += (_, _) => { box.Focus(FocusState.Programmatic); box.SelectionStart = cursor ?? box.Text.Length; };
        }
        if (note.IsTrashed) return;
        var add = new Button { Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { new FontIcon { Glyph = "\uE710", FontSize = 14 }, new TextBlock { Text = "Add item" } } }, Padding = new(3, 6, 12, 6), Style = (Style)Application.Current.Resources["SubtleButtonStyle"], Margin = new(0, 4, 0, 0) };
        add.Click += (_, _) => AddItem(note, items.Count, 0);
        Checklist.Children.Add(add);
    }
}
