using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.System;

namespace NeatlyApp;

/// <summary>
/// The open note's checklist. What's left to do comes first and what's finished goes under "Completed", as on Android.
/// An item with sub-items only moves there once it's ticked itself.
/// </summary>
public sealed partial class MainWindow
{
    private readonly Dictionary<string, ItemRow> _itemRows = [];
    private Note? _listed;
    private Button? _addItem, _doneHeader;
    private FontIcon? _doneArrow;
    private TextBlock? _doneText;
    private bool _showDone = true;

    private double ItemSize => 16 * _settings.TextSize / 100.0;
    /// <summary>The rows from top to bottom, including the finished ones if they're shown.</summary>
    private List<ItemRow> ItemRows => [.. Checklist.Children.OfType<ItemRow>()];
    internal TextBox? ItemBox(int index) => index < 0 ? null : ItemRows.ElementAtOrDefault(index)?.Box;

    private static bool AllDone(Note note) => note.Items.Where(i => i.Text.Trim().Length > 0).ToList() is { Count: > 0 } written && written.All(i => i.Checked);

    // ---- Showing it --------------------------------------------------------------------------

    /// <param name="cursor">Where in the focused item the cursor goes, or null for its end.</param>
    private void BuildChecklist(Note note, string? focus = null, int? cursor = null)
    {
        PutDown();
        // Rows glide from where they were to where they are now.
        var before = note == _listed ? Checklist.Children.ToDictionary(r => r, r => r.ActualOffset.Y + r.Translation.Y) : null;
        foreach (var row in _itemRows.Values) { row.TranslationTransition = null; row.Translation = Vector3.Zero; }
        if (note != _listed) { Checklist.Children.Clear(); _itemRows.Clear(); _listed = note; }

        var wanted = new List<UIElement>();
        var groups = note.Groups;
        foreach (var i in groups.Where(g => !g[0].Checked).SelectMany(g => g)) wanted.Add(RowFor(note, i));
        if (!note.IsTrashed) wanted.Add(_addItem ??= AddButton());
        var done = groups.Where(g => g[0].Checked).SelectMany(g => g).ToList();
        if (done.Count > 0)
        {
            wanted.Add(_doneHeader ??= DoneHeader());
            _doneText!.Text = $"{done.Count} completed";
            _doneArrow!.Glyph = _showDone ? "\uE70D" : "\uE76C";
            AutomationProperties.SetName(_doneHeader, $"{done.Count} completed, {(_showDone ? "shown" : "hidden")}");
            if (_showDone) foreach (var i in done) wanted.Add(RowFor(note, i));
        }
        Place(Checklist.Children, wanted);
        foreach (var gone in _itemRows.Values.Where(r => !wanted.Contains(r)).ToList()) _itemRows.Remove(gone.Id);

        if (focus != null && _itemRows.TryGetValue(focus, out var at)) PutCursor(at, cursor);
        if (before == null) return;
        Checklist.UpdateLayout();
        foreach (var e in Checklist.Children)
            if (!before.TryGetValue(e, out var was)) Motion.Enter(e, -10);
            else if (Math.Abs(was - e.ActualOffset.Y) > 1) Motion.Glide(e, 0, was - e.ActualOffset.Y);
    }

    /// <summary>Puts these in a panel in this order, touching as few as it can: one that's taken out loses the cursor.</summary>
    private static void Place(UIElementCollection panel, List<UIElement> wanted)
    {
        for (var i = panel.Count - 1; i >= 0; i--) if (!wanted.Contains(panel[i])) panel.RemoveAt(i);
        for (var i = 0; i < wanted.Count; i++)
        {
            if (i < panel.Count && panel[i] == wanted[i]) continue;
            var at = panel.IndexOf(wanted[i]);
            if (at < 0) panel.Insert(i, wanted[i]);
            else if (at == i + 1 && wanted.IndexOf(panel[i]) is var to && to < panel.Count) panel.Move((uint)i, (uint)to); // This one's leaving, rather than all the others moving up.
            else panel.Move((uint)at, (uint)i);
            if (panel[i] != wanted[i]) i--;
        }
    }

    private static void PutCursor(ItemRow row, int? cursor)
    {
        if (row.Box.IsLoaded) Now(); else row.Box.Loaded += Later;
        void Later(object sender, RoutedEventArgs e) { row.Box.Loaded -= Later; Now(); }
        void Now() { row.Box.Focus(FocusState.Programmatic); row.Box.Select(Math.Min(cursor ?? int.MaxValue, row.Box.Text.Length), 0); }
    }

    private ItemRow RowFor(Note note, ChecklistItem item)
    {
        if (!_itemRows.TryGetValue(item.Id, out var row)) _itemRows[item.Id] = row = NewRow(note, item);
        row.Show(item, note.IsTrashed, ItemSize);
        return row;
    }

    private Button AddButton()
    {
        var b = new Button
        {
            Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { new FontIcon { Glyph = "\uE710", FontSize = 14 }, new TextBlock { Text = "Add item" } } },
            Padding = new(3, 6, 12, 6), Margin = new(ItemRow.GripWidth, 4, 0, 0), Style = (Style)Application.Current.Resources["SubtleButtonStyle"],
        };
        b.Click += (_, _) => { if (_note is { IsTrashed: false } note) AddItem(note, null); };
        return b;
    }

    private Button DoneHeader()
    {
        _doneArrow = new() { FontSize = 12 };
        _doneText = new() { Style = (Style)Application.Current.Resources["BodyText"] };
        var b = new Button
        {
            Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, Children = { _doneArrow, _doneText } },
            Padding = new(4, 6, 12, 6), Margin = new(ItemRow.GripWidth, 12, 0, 2), Style = (Style)Application.Current.Resources["SubtleButtonStyle"],
        };
        b.Click += (_, _) => ShowDone(!_showDone);
        return b;
    }

    internal void ShowDone(bool show)
    {
        _showDone = show;
        if (_note is not { IsChecklist: true } note) return;
        TakeInItems();
        BuildChecklist(note);
    }

    // ---- Changing it -------------------------------------------------------------------------

    /// <summary>Takes in typing Windows hasn't reported yet, so nothing that follows can lose it.</summary>
    private void TakeInItems()
    {
        var any = false;
        foreach (var row in _itemRows.Values) any |= row.TakeIn();
        if (any) Changed();
    }

    /// <summary>Changes the list and shows it. An item that had the cursor keeps it.</summary>
    private void Edit(Note note, Action change, string? focus = null, int? cursor = null)
    {
        TakeInItems();
        change();
        Changed();
        BuildChecklist(note, focus, cursor);
    }

    private void AddItem(Note note, ChecklistItem? after, string text = "")
    {
        TakeInItems();
        var added = note.AddItem(after);
        added.Text = text;
        Changed();
        BuildChecklist(note, added.Id);
    }

    /// <summary>Enter: what's after the cursor goes to an item of its own.</summary>
    internal void SplitItem(Note note, int index, TextBox box)
    {
        TakeInItems();
        var item = ItemRows[index].Item;
        var (before, after) = (box.Text[..box.SelectionStart], box.Text[(box.SelectionStart + box.SelectionLength)..]);
        if (before.Length == 0 && after.Length > 0 && box.SelectionLength == 0)
        {
            // From the start of an item, a new one goes above it.
            Edit(note, () => note.InsertItem(note.Items.TakeWhile(i => i.Id != item.Id).Count(), item.Indent));
            return;
        }
        if (after.Length > 0 || box.SelectionLength > 0) item.Text = before;
        var added = note.AddItem(item);
        added.Text = after;
        Changed();
        BuildChecklist(note, added.Id, 0);
    }

    /// <summary>Backspace at the start of an item: a sub-item becomes a normal one, and others join the end of the one above. An empty first item just goes.</summary>
    internal void JoinItem(Note note, int index)
    {
        TakeInItems();
        var rows = ItemRows;
        var item = rows[index].Item;
        if (item.Indent > 0) { Edit(note, () => note.SetIndent(item, 0)); return; }
        var into = rows[index > 0 ? index - 1 : 1].Item;
        var at = index > 0 ? into.Text.Length : 0;
        Edit(note, () => { if (index > 0) into.Text += item.Text; note.RemoveItem(item); }, into.Id, at);
    }

    internal void Indent(Note note, ChecklistItem item, int indent)
    {
        if (ItemRows.FirstOrDefault()?.Id == item.Id && indent > 0) return; // Nothing's shown above it.
        Edit(note, () => note.SetIndent(item, indent));
    }

    internal void MoveItem(Note note, ChecklistItem item, int by) { if (!item.Checked || item.Indent > 0) Edit(note, () => note.Move(item, by)); }

    /// <summary>Changes the whole list, and offers to undo that.</summary>
    internal void Tidy(Note note, string said, Action change, string? focus = null)
    {
        TakeInItems();
        var before = NoteStore.Snapshot(note);
        Edit(note, change, focus);
        if (before.SameTextAs(NoteStore.Snapshot(note))) return;
        Say(said, undo: () =>
        {
            if (!Store.Notes.Contains(note) || note.IsTrashed) return;
            if (note == _note) { Edit(note, () => note.RestoreItems(before)); return; }
            note.RestoreItems(before);
            if (Try(() => Store.Save(note))) Refresh();
        });
    }

    private void OnUntickAll(object sender, RoutedEventArgs e) { if (_note is { } n) Tidy(n, "All items unticked", n.UntickAll); }
    private void OnSortItems(object sender, RoutedEventArgs e) { if (_note is { } n) Tidy(n, "Sorted from A to Z", n.SortItems); }
    private void OnClearTicked(object sender, RoutedEventArgs e)
    {
        if (_note is not { } n) return;
        var gone = n.Items.Count(i => i.Checked);
        Tidy(n, gone == 1 ? "1 completed item removed" : $"{gone} completed items removed", n.RemoveTicked);
    }

    /// <summary>Whether the cursor is on the first or last line of a box, so an arrow key would leave it.</summary>
    private static bool OnEdge(TextBox box, bool top)
    {
        if (box.Text.Length == 0) return true;
        double Y(int i) => box.GetRectFromCharacterIndex(Math.Clamp(i, 0, box.Text.Length - 1), i >= box.Text.Length).Y;
        return Math.Abs(Y(box.SelectionStart + box.SelectionLength) - Y(top ? 0 : box.Text.Length)) < 2;
    }

    private ItemRow NewRow(Note note, ChecklistItem item)
    {
        var row = new ItemRow(item, Root.Resources);
        var (box, check) = (row.Box, row.Check);
        check.Click += (_, _) =>
        {
            TakeInItems();
            var had = AllDone(note);
            note.Tick(row.Item, check.IsChecked == true);
            if (!had && AllDone(note)) { Celebrate(check); Motion.Pop(ProgressText); }
            Changed();
            BuildChecklist(note);
        };
        box.TextChanged += (_, _) => { if (!note.IsTrashed && row.TakeIn()) Changed(); };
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
                TakeInItems();
                var last = row.Item;
                foreach (var line in lines.Skip(1)) (last = note.AddItem(last)).Text = line;
                Changed(); BuildChecklist(note, last.Id);
            }
            catch (Exception ex) when (ex is System.Runtime.InteropServices.COMException or UnauthorizedAccessException) { /* Another app is using the clipboard. */ }
        };
        box.PreviewKeyDown += (_, e) => e.Handled = !note.IsTrashed && Press(note, row, e.Key, e.KeyStatus.IsMenuKeyDown, IsHeld(VirtualKey.Shift), IsHeld(VirtualKey.Control));
        row.DueChip.Click += (_, _) => PickDue(note, row);
        row.More.Click += (_, _) => ItemMenu(note, row).ShowAt(row.More, new Microsoft.UI.Xaml.Controls.Primitives.FlyoutShowOptions { Placement = Microsoft.UI.Xaml.Controls.Primitives.FlyoutPlacementMode.BottomEdgeAlignedRight });
        foreach (var e in (UIElement[])[row.Handle, check, row.More]) e.ContextRequested += (_, a) => { if (note.IsTrashed) return; a.Handled = true; ItemMenu(note, row).ShowAt(row.More); };
        row.Handle.PointerPressed += (_, e) => PickUp(note, row, e);
        row.Handle.PointerMoved += (_, e) => Drag(e);
        row.Handle.PointerReleased += (_, e) => { if (_drag != null) { e.Handled = true; LetGo(); } };
        row.Handle.PointerCaptureLost += (_, _) => Cancel();
        row.Handle.PointerCanceled += (_, _) => Cancel();
        return row;
    }

    private static bool IsHeld(VirtualKey key) => Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(key).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);

    /// <summary>A key pressed in an item. True if it did something here.</summary>
    internal bool Press(Note note, ItemRow row, VirtualKey key, bool alt, bool shift, bool ctrl)
    {
        var (box, rows) = (row.Box, ItemRows);
        var index = rows.IndexOf(row);
        switch (key)
        {
            case VirtualKey.Up or VirtualKey.Down when alt:
                MoveItem(note, row.Item, key == VirtualKey.Up ? -1 : 1); return true;
            case VirtualKey.Enter when ctrl:
                check(row); return true;
            case VirtualKey.Enter:
                SplitItem(note, index, box); return true;
            // Where there's nothing to do, Tab goes to the next thing as usual.
            case VirtualKey.Tab when !ctrl && !alt && row.Item.Indent == (shift ? 1 : 0) && (shift || index > 0):
                Indent(note, row.Item, shift ? 0 : 1); return true;
            case VirtualKey.Back when box.SelectionStart == 0 && box.SelectionLength == 0 && (row.Item.Indent > 0 || rows.Count > 1 && (index > 0 || box.Text.Length == 0)):
                JoinItem(note, index); return true;
            case VirtualKey.Up or VirtualKey.Down when !shift && ItemBox(index + (key == VirtualKey.Up ? -1 : 1)) is { } next && OnEdge(box, key == VirtualKey.Up):
                next.Focus(FocusState.Programmatic);
                next.SelectionStart = Math.Min(box.SelectionStart, next.Text.Length);
                return true;
        }
        return false;

        static void check(ItemRow row) => ((Microsoft.UI.Xaml.Automation.Provider.IToggleProvider)new Microsoft.UI.Xaml.Automation.Peers.CheckBoxAutomationPeer(row.Check).GetPattern(Microsoft.UI.Xaml.Automation.Peers.PatternInterface.Toggle)).Toggle();
    }

    // ---- Options and due dates ---------------------------------------------------------------

    private MenuFlyout ItemMenu(Note note, ItemRow row)
    {
        var (menu, item) = (new MenuFlyout(), row.Item);
        void Add(string text, string glyph, string keys, Action act, bool can = true)
        {
            var i = new MenuFlyoutItem { Text = text, Icon = new FontIcon { Glyph = glyph }, KeyboardAcceleratorTextOverride = keys, IsEnabled = can };
            i.Click += (_, _) => { if (note == _note) act(); };
            menu.Items.Add(i);
        }
        Add(item.Due == null ? "Add due date" : "Change due date", "\uE787", "", () => PickDue(note, row));
        if (item.Due != null) Add("Remove due date", "\uE711", "", () => Edit(note, () => row.Item.Due = null));
        menu.Items.Add(new MenuFlyoutSeparator());
        if (item.Indent > 0) Add("Make a normal item", "\uE76B", "Shift+Tab", () => Indent(note, row.Item, 0));
        else Add("Make a sub-item", "\uE76C", "Tab", () => Indent(note, row.Item, 1), ItemRows.FirstOrDefault() != row);
        var open = !note.Groups.First(g => g.Any(i => i.Id == item.Id))[0].Checked;
        Add("Move up", "\uE74A", "Alt+Up", () => MoveItem(note, row.Item, -1), open && ItemRows.IndexOf(row) > item.Indent);
        Add("Move down", "\uE74B", "Alt+Down", () => MoveItem(note, row.Item, 1), open);
        menu.Items.Add(new MenuFlyoutSeparator());
        Add("Delete item", "\uE74D", "", () => Tidy(note, "Item deleted", () => note.RemoveItem(row.Item)));
        return menu;
    }

    /// <summary>A few likely days, and a calendar for the rest.</summary>
    internal Flyout PickDue(Note note, ItemRow row)
    {
        var flyout = new Flyout();
        var today = DateOnly.FromDateTime(DateTime.Now);
        void Choose(DateOnly? day) { flyout.Hide(); if (note == _note && _itemRows.ContainsValue(row)) Edit(note, () => row.Item.Due = day); }

        var quick = new Grid { ColumnSpacing = 6 };
        foreach (var (name, day) in ((string, DateOnly)[])[("Today", today), ("Tomorrow", today.AddDays(1)), ("Next week", today.AddDays(7 - ((int)today.DayOfWeek + 6) % 7))])
        {
            var b = new Button { Content = name, HorizontalAlignment = HorizontalAlignment.Stretch };
            ToolTipService.SetToolTip(b, day.ToString("dddd d MMMM"));
            b.Click += (_, _) => Choose(day);
            Grid.SetColumn(b, quick.ColumnDefinitions.Count);
            quick.ColumnDefinitions.Add(new() { Width = new(1, GridUnitType.Star) });
            quick.Children.Add(b);
        }
        var calendar = new CalendarView { SelectionMode = CalendarViewSelectionMode.Single, BorderThickness = new(0), HorizontalAlignment = HorizontalAlignment.Stretch };
        AutomationProperties.SetName(calendar, "Due date");
        if (row.Item.Due is { } due)
        {
            var at = new DateTimeOffset(due.ToDateTime(new(12, 0)));
            calendar.SelectedDates.Add(at); calendar.SetDisplayDate(at);
        }
        // Clicking the chosen day again clears it, which takes the date away.
        calendar.SelectedDatesChanged += (_, e) => Choose(e.AddedDates.Count > 0 ? DateOnly.FromDateTime(e.AddedDates[0].LocalDateTime) : null);
        var all = new StackPanel { Spacing = 8, Width = 344, Children = { quick, calendar } };
        if (row.Item.Due != null)
        {
            var none = new Button { Content = "Remove due date", HorizontalAlignment = HorizontalAlignment.Stretch };
            none.Click += (_, _) => Choose(null);
            all.Children.Add(none);
        }
        flyout.Content = all;
        flyout.ShowAt(row.Item.Due != null ? row.DueChip : row.More, new Microsoft.UI.Xaml.Controls.Primitives.FlyoutShowOptions { Placement = Microsoft.UI.Xaml.Controls.Primitives.FlyoutPlacementMode.Bottom });
        return flyout;
    }

    // ---- Dragging ----------------------------------------------------------------------------

    /// <summary>An item being dragged. Rows only look as if they move until it's let go, and then the list changes once.</summary>
    private sealed class Dragging
    {
        public required Note Note; public required ItemRow Row; public required uint Pointer;
        /// <summary>Where it was picked up, and where the pointer is now: down the list, and down what's visible of it.</summary>
        public required double From; public double At;
        /// <summary>What moves: the item and its sub-items.</summary>
        public List<ItemRow> Block = [];
        /// <summary>What it can move past, nearest first: groups if it's a normal item, otherwise rows.</summary>
        public List<List<ItemRow>> Above = [], Below = [];
        public bool Lifted; public int By;
        public DispatcherTimer Scroll = new() { Interval = TimeSpan.FromMilliseconds(16) };
    }
    private Dragging? _drag;

    private static double Tall(IEnumerable<ItemRow> rows) => rows.Sum(r => r.ActualHeight + r.Margin.Top + r.Margin.Bottom);

    private void PickUp(Note note, ItemRow row, PointerRoutedEventArgs e)
    {
        var at = e.GetCurrentPoint(ChecklistScroll);
        if (_drag != null || note.IsTrashed || e.Pointer.PointerDeviceType == Microsoft.UI.Input.PointerDeviceType.Mouse && !at.Properties.IsLeftButtonPressed) return;
        if (!row.Handle.CapturePointer(e.Pointer)) return;
        e.Handled = true;
        StartDrag(note, row, at.Position.Y, e.Pointer.PointerId);
    }

    internal void StartDrag(Note note, ItemRow row, double y, uint pointer = 0)
    {
        _drag = new() { Note = note, Row = row, Pointer = pointer, From = y + ChecklistScroll.VerticalOffset, At = y };
        _drag.Scroll.Tick += (_, _) => ScrollWhileDragging();
    }

    private void Drag(PointerRoutedEventArgs e)
    {
        if (_drag == null || e.Pointer.PointerId != _drag.Pointer) return;
        e.Handled = true;
        DragTo(e.GetCurrentPoint(ChecklistScroll).Position.Y);
    }

    internal void DragTo(double y)
    {
        if (_drag is not { } d) return;
        d.At = y;
        var by = y + ChecklistScroll.VerticalOffset - d.From;
        if (!d.Lifted)
        {
            if (Math.Abs(by) < 4) return;
            if (!Lift(d)) { Cancel(); return; }
        }
        by = Math.Clamp(by, -d.Above.Sum(Tall), d.Below.Sum(Tall));
        foreach (var r in d.Block) r.Translation = new(0, (float)by, 0);
        // It's past something once it's halfway over it.
        var (past, sofar, way) = (0, 0.0, by > 0 ? d.Below : d.Above);
        foreach (var g in way) { var tall = Tall(g); if (Math.Abs(by) < sofar + tall / 2) break; sofar += tall; past++; }
        d.By = by > 0 ? past : -past;
        var room = (float)Tall(d.Block);
        for (var i = 0; i < d.Below.Count; i++) foreach (var r in d.Below[i]) Shift(r, i < d.By ? -room : 0);
        for (var i = 0; i < d.Above.Count; i++) foreach (var r in d.Above[i]) Shift(r, i < -d.By ? room : 0);
        static void Shift(ItemRow r, float y) { if (r.Translation.Y != y) r.Translation = new(0, y, 0); }
    }

    private bool Lift(Dragging d)
    {
        TakeInItems();
        List<ItemRow> Rows(IEnumerable<ChecklistItem> items) => [.. items.Select(i => _itemRows.GetValueOrDefault(i.Id)).OfType<ItemRow>()];
        var groups = d.Note.Groups.Where(g => !g[0].Checked).Select(Rows).ToList();
        var ways = groups.Any(g => g.FirstOrDefault() == d.Row) ? groups : [.. groups.SelectMany(g => g).Select(r => new List<ItemRow> { r })];
        var at = ways.FindIndex(g => g.FirstOrDefault() == d.Row);
        if (at < 0) return false;
        (d.Lifted, d.Block, d.Below) = (true, ways[at], ways[(at + 1)..]);
        d.Above = ways[(ways == groups ? 0 : 1)..at]; // Nothing can be a sub-item above the first item.
        d.Above.Reverse();
        foreach (var r in d.Above.Concat(d.Below).SelectMany(g => g)) if (Motion.On) r.TranslationTransition = new() { Duration = TimeSpan.FromMilliseconds(Motion.Quick + 40) };
        foreach (var r in d.Block) Canvas.SetZIndex(r, r == d.Row ? 1 : 2);
        d.Row.Lift(Paper.Background, Tall(d.Block));
        d.Scroll.Start();
        return true;
    }

    /// <summary>Near the top or bottom of the page, the list scrolls by itself.</summary>
    private void ScrollWhileDragging()
    {
        if (_drag is not { } d) return;
        const double edge = 44;
        var speed = d.At < edge ? d.At - edge : Math.Max(0, d.At - (ChecklistScroll.ActualHeight - edge));
        if (speed == 0) return;
        ChecklistScroll.ChangeView(null, ChecklistScroll.VerticalOffset + Math.Clamp(speed, -edge, edge) / 4, null, true);
        DragTo(d.At);
    }

    internal void LetGo()
    {
        if (_drag is not { } d) return;
        // Ending it here first, because letting go of the pointer says it was lost.
        if (!d.Lifted || d.By == 0 || d.Note != _note) { Cancel(); return; }
        TakeInItems();
        d.Note.Move(d.Row.Item, d.By);
        Changed();
        BuildChecklist(d.Note);
    }

    /// <summary>Puts a dragged item back where it was.</summary>
    private void Cancel()
    {
        if (_drag is not { } d) return;
        if (d.Lifted && d.Note == _note) BuildChecklist(d.Note); else PutDown();
    }

    private void PutDown()
    {
        if (_drag is not { } d) return;
        _drag = null;
        d.Scroll.Stop();
        d.Row.Settle();
        foreach (var r in d.Block) Canvas.SetZIndex(r, 0);
        d.Row.Handle.ReleasePointerCaptures();
    }
}
