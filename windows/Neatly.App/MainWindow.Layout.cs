using Microsoft.UI.Input;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Windows.System;

namespace NeatlyApp;

/// <summary>The space between the list and the open note, which can be dragged.</summary>
public sealed partial class Divider : Grid
{
    public Divider() => ProtectedCursor = InputSystemCursor.Create(InputSystemCursorShape.SizeWestEast);
}

/// <summary>How the window shares its space between the cards and the open note, and what Settings changes.</summary>
public sealed partial class MainWindow
{
    private const double LeastPaper = 400, LeastList = 316, Gap = 8;
    private int _columns = 1;
    private uint? _dragging;

    internal Settings Choices => _settings;
    internal int Columns => _columns;
    internal bool ListShown => ListPane.Visibility == Visibility.Visible;
    internal bool NoteShown => Paper.Visibility == Visibility.Visible;
    internal double NoteWidth => Paper.ActualWidth;

    /// <summary>A note is open where the list was.</summary>
    private bool Reading => !_settings.NoteBeside && _note != null;

    internal void LayOut()
    {
        var width = Body.ActualWidth;
        if (_store == null || width <= 0) return;
        var beside = _settings.NoteBeside;
        static Visibility Show(bool on) => on ? Visibility.Visible : Visibility.Collapsed;
        ListPane.Visibility = Show(!Reading);
        Divider.Visibility = Show(beside);
        Paper.Visibility = Show(beside || Reading);
        BackButton.Visibility = Show(Reading);
        HideButton.Visibility = Show(beside);
        var paper = !beside ? 0 : Math.Clamp(width * _settings.NoteShare / 1000, LeastPaper, Math.Max(LeastPaper, width - Gap - LeastList));
        var list = Math.Floor(beside ? width - Gap - paper : width);
        // In proportion, so that while the window is being resized neither is squeezed until this runs again.
        ListColumn.Width = Reading ? new(0) : new(list, GridUnitType.Star);
        PaperColumn.Width = beside ? new(paper, GridUnitType.Star) : Reading ? new(1, GridUnitType.Star) : new(0);
        PaperColumn.MinWidth = beside ? LeastPaper : 0;
        GapColumn.Width = new(beside || Reading ? Gap : 0);
        if (!Reading) SetColumns(list);
    }

    private int _photoWidth = 400;

    private void SetColumns(double list)
    {
        var columns = _settings.Cards switch { CardLayout.One => 1, CardLayout.Two => list >= 440 ? 2 : 1, _ => Math.Max(1, (int)(list / 260)) };
        var look = new CardLook(_settings.PreviewLines, _settings.PreviewLines, 2, columns > 1 ? 1 : 2);
        var changed = look != NoteRow.Look;
        ShowTypeIcons(list >= 400); // With less there's only room for their names.
        // Photos are loaded just large enough for the cards, and again if those grow.
        var photo = (int)Math.Ceiling(list / columns * (Root.XamlRoot?.RasterizationScale ?? 1) / 200) * 200;
        if (photo > _photoWidth) { _photoWidth = photo; foreach (var row in _rows.Values) row.ForgetPhoto(); changed |= _rows.Count > 0; }
        void Fit()
        {
            NoteRow.Look = look;
            _columns = columns;
            if (changed) Refresh();
            if (NoteList.ItemsPanelRoot is CardPanel panel) panel.Columns = columns;
        }
        // The cards slide when there are more or fewer columns, but not while the window or the space between is dragged.
        if (columns != _columns) Glide(Fit); else Fit();
        if (changed) ShowCard(NoteList.SelectedItem);
    }

    private bool? _typeIcons;
    private void ShowTypeIcons(bool on)
    {
        if (on == _typeIcons) return;
        _typeIcons = on;
        foreach (var (type, glyph) in Types.Items.Skip(1).Zip((string[])["\uE70B", "\uE9D5", "\uE91B"])) type.Icon = on ? new FontIcon { Glyph = glyph, FontSize = 16 } : null;
    }

    /// <summary>Fits the bars around the open note to its width.</summary>
    private void OnPaperSized(object sender, SizeChangedEventArgs e)
    {
        var width = e.NewSize.Width;
        var side = width < 600 ? 26 : 40;
        Status.Opacity = width < 470 && _note?.IsTrashed == false ? 0 : 1; // There's only room for the buttons.
        Page.Padding = new(side, 10, side, 0);
        NoteBar.Padding = new(side - (Reading ? 14 : 0), 10, width < 600 ? 6 : 14, 0);
        ToolRow.Margin = width < 600 ? new(8, 8, 8, 10) : new(16, 8, 16, 16);
        var each = Math.Clamp(Math.Floor((width - 2 - 16 - 12 - 46) / 14), 30, 40);
        if (Tools.PrimaryCommands.OfType<ButtonBase>().FirstOrDefault()?.Width == each) return;
        foreach (var b in Tools.PrimaryCommands.OfType<ButtonBase>()) b.Width = each;
        FitTools();
    }

    /// <summary>The formatting bar only works out again which buttons fit if it's told to.</summary>
    private void FitTools() => DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
    {
        Tools.IsDynamicOverflowEnabled = false;
        Tools.IsDynamicOverflowEnabled = true;
    });

    private void OnToolsFirstShown(object sender, SizeChangedEventArgs e) { ToolRow.SizeChanged -= OnToolsFirstShown; FitTools(); }

    // ---- Showing and hiding the open note ----------------------------------------------------

    /// <summary>Keeps the open note beside the list, or hides it until a note is opened.</summary>
    internal void PutBeside(bool on)
    {
        if (on == _settings.NoteBeside) return;
        if (!on && !Leave()) return;
        _settings.NoteBeside = on;
        var (reading, was) = (!ListShown, _note);
        Glide(() =>
        {
            UseList();
            if (on) { if (_note == null) OpenFirst(); } else Shut();
            Refresh();
            LayOut();
        });
        if (was != null && _rows.TryGetValue(was, out var row)) ShowCard(row); // Keep your place.
        if (on && !reading) Motion.Enter(Paper, 0, 48);
        else if (on) Motion.Enter(ListPane, 0, -28);
    }

    /// <summary>With no note beside it, the list opens what you click and has nothing to keep selected.</summary>
    private void UseList()
    {
        _refreshing = true;
        NoteList.SelectionMode = _settings.NoteBeside && !Picking ? ListViewSelectionMode.Single : ListViewSelectionMode.None;
        NoteList.IsItemClickEnabled = !_settings.NoteBeside || Picking;
        _refreshing = false;
    }

    private void OnNoteClicked(object sender, ItemClickEventArgs e) 
    {
        if (e.ClickedItem is not NoteRow { Note: var note }) return;
        bool control = IsHeld(VirtualKey.Control), shift = IsHeld(VirtualKey.Shift);
        if (Picking || control || shift) Later(() => PickWith(note, shift));
        else if (!_settings.NoteBeside) Open(note);
    }

    /// <summary>Closes the note that's covering the list.</summary>
    internal void GoBack()
    {
        if (!Reading) return;
        var was = _note!;
        Shut();
        if (_note != null) return; // It couldn't be saved.
        Motion.Fade(ListPane);
        Refresh();
        NoteList.UpdateLayout();
        if (!_rows.TryGetValue(was, out var row) || !_shown.Contains(row)) return;
        ShowCard(row);
        if (NoteList.ContainerFromItem(row) is ListViewItem card) Motion.Pop(card, 1.05f); // Its card settles back into the list.
        (NoteList.ContainerFromItem(row) as Control)?.Focus(FocusState.Programmatic);
    }

    private void OnBack(object sender, RoutedEventArgs e) => GoBack();
    private void OnHide(object sender, RoutedEventArgs e) => PutBeside(false);

    private void OnPaperKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != VirtualKey.Escape || !Reading) return;
        e.Handled = true;
        GoBack();
    }

    private void OnPaperPressed(object sender, PointerRoutedEventArgs e)
    {
        if (!Reading || !e.GetCurrentPoint(Paper).Properties.IsXButton1Pressed) return;
        e.Handled = true;
        GoBack();
    }

    private void OnViewOpening(object? sender, object e)
    {
        ViewMenu.Items.Clear();
        foreach (var (cards, text) in (ReadOnlySpan<(CardLayout, string)>)[(CardLayout.Two, "Two columns"), (CardLayout.One, "One column"), (CardLayout.Fill, "As many columns as fit")])
        {
            var choice = new RadioMenuFlyoutItem { Text = text, GroupName = "cards", IsChecked = _settings.Cards == cards };
            choice.Click += (_, _) => { _settings.Cards = cards; LayOut(); };
            ViewMenu.Items.Add(choice);
        }
        ViewMenu.Items.Add(new MenuFlyoutSeparator());
        var beside = new ToggleMenuFlyoutItem { Text = "Open notes beside the list", IsChecked = _settings.NoteBeside, KeyboardAcceleratorTextOverride = "F9" };
        beside.Click += (_, _) => PutBeside(beside.IsChecked);
        ViewMenu.Items.Add(beside);
    }

    // ---- Dragging the space between ----------------------------------------------------------

    private void OnDividerPressed(object sender, PointerRoutedEventArgs e)
    {
        if (Divider.CapturePointer(e.Pointer)) _dragging = e.Pointer.PointerId;
        e.Handled = true;
    }

    private void OnDividerMoved(object sender, PointerRoutedEventArgs e)
    {
        if (_dragging != e.Pointer.PointerId || Body.ActualWidth <= 0) return;
        _settings.NoteShare = (int)Math.Round((Body.ActualWidth - e.GetCurrentPoint(Body).Position.X - Gap / 2) / Body.ActualWidth * 1000);
        LayOut();
    }

    private void OnDividerReleased(object sender, PointerRoutedEventArgs e)
    {
        if (_dragging == null) return;
        _dragging = null;
        Grip.Opacity = 0;
        Divider.ReleasePointerCaptures();
        _settings.Save();
    }

    private void OnDividerEntered(object sender, PointerRoutedEventArgs e) => Grip.Opacity = 1;
    private void OnDividerExited(object sender, PointerRoutedEventArgs e) { if (_dragging == null) Grip.Opacity = 0; }
    private void OnDividerReset(object sender, DoubleTappedRoutedEventArgs e) { _settings.NoteShare = 500; _settings.Save(); LayOut(); }

    // ---- What Settings changes ---------------------------------------------------------------

    internal void ApplyColours()
    {
        Themes.Apply(_settings.Colours, _settings.PureBlack);
        Root.RequestedTheme = _settings.Mode;
        // The buttons for closing and resizing the window belong to Windows, so they need telling too.
        AppWindow.TitleBar.PreferredTheme = _settings.Mode switch { ElementTheme.Light => TitleBarTheme.Light, ElementTheme.Dark => TitleBarTheme.Dark, _ => TitleBarTheme.UseDefaultAppMode };
        if (_store == null) return;
        Editor.ShowAgain();
        Refresh();
        Tint();
    }

    internal void ApplyTextSize()
    {
        Editor.SetScale(_settings.TextSize / 100f);
        foreach (var row in ItemRows) row.Box.FontSize = ItemSize;
    }

    internal void ApplyTrashDays()
    {
        Store.TrashDays = _settings.TrashDays;
        TrashText.Text = $"Notes in the trash are deleted after {Store.TrashDays} days.";
    }

    internal void NameNewButton()
    {
        var name = _settings.StartWithChecklist ? "New checklist" : "New note";
        ToolTipService.SetToolTip(NewButton, name);
        AutomationProperties.SetName(NewButton, name);
    }

    internal void ShowGreeting()
    {
        if (_section == Section.Notes && !Searching) SectionTitle.Text = Times.Greeting + (_settings.UserName is { Length: > 0 } name ? ", " + name : "");
    }
}
