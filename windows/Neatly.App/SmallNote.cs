using System.Runtime.InteropServices;
using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>
/// One note in a small window of its own, which stays above other windows. Quick notes are written in one too. The note is
/// only ever open in one place: opening it in the main window closes this.
/// </summary>
internal sealed partial class SmallNote : Window
{
    private readonly MainWindow _main;
    private readonly NoteVersion _opened;
    private readonly DispatcherTimer _save = new() { Interval = TimeSpan.FromMilliseconds(600) };
    private readonly Grid _page;
    private readonly TextBox _title;
    private readonly NoteEditor _text = new();
    private readonly StackPanel _items = new() { Padding = new(0, 0, 12, 12) };
    private readonly ScrollViewer _list;
    private readonly TextBlock _photos;
    private readonly ToggleButton _top;
    private bool _loading = true, _closed;
    private string _shown = "";

    internal Note Note { get; }

    internal SmallNote(MainWindow main, Note note)
    {
        (_main, Note, _opened) = (main, note, NoteStore.Snapshot(note));
        ExtendsContentIntoTitleBar = true;
        AppWindow.SetIcon("Assets/AppIcon.ico");
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Standard;
        if (AppWindow.Presenter is OverlappedPresenter p) (p.IsAlwaysOnTop, p.IsMaximizable) = (true, false);

        Button In(ButtonBase b, string glyph, string name)
        {
            (b.Content, b.Width, b.Height, b.Padding) = (new FontIcon { Glyph = glyph, FontSize = 12 }, 36, 28, new(0));
            if (b is Button) b.Style = Look("SubtleButtonStyle");
            ToolTipService.SetToolTip(b, name);
            AutomationProperties.SetName(b, name);
            return (b as Button)!;
        }
        var open = new Button();
        In(open, "\uE8A7", "Open in Neatly");
        open.Click += (_, _) => _main.TakeBack(Note);
        _top = new() { IsChecked = true, BorderThickness = new(0) };
        In(_top, "\uE718", "Keep on top");
        _top.Background = new SolidColorBrush(Colors.Transparent);
        _top.Click += (_, _) => { if (AppWindow.Presenter is OverlappedPresenter o) o.IsAlwaysOnTop = _top.IsChecked == true; };
        // Only the empty part moves the window, or the buttons couldn't be clicked.
        var drag = new Grid { Background = new SolidColorBrush(Colors.Transparent) };
        Grid.SetColumn(_top, 1); Grid.SetColumn(drag, 2);
        var bar = new Grid { Height = 32, Padding = new(4, 2, 0, 0), ColumnSpacing = 2, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { open, _top, drag } };

        _title = Plain("Title", 20);
        _title.FontFamily = (FontFamily)Application.Current.Resources["TitleFont"];
        _title.FontWeight = Microsoft.UI.Text.FontWeights.Bold;
        _title.AcceptsReturn = false;
        _title.Margin = new(6, 0, 6, 0); // Its own edge makes up the rest.
        _title.TextChanged += (_, _) => TakeTitle();
        _title.PreviewKeyDown += (_, e) => { if (e.Key == VirtualKey.Enter) { e.Handled = true; FocusText(); } };
        _photos = new() { Style = Look("SmallText"), Margin = new(16, 2, 16, 4), Visibility = Visibility.Collapsed };
        _text.Margin = new(16, 0, 4, 0);
        _list = new() { Content = _items, Margin = new(16, 0, 0, 0) };
        Grid.SetRow(_title, 1); Grid.SetRow(_photos, 2); Grid.SetRow(_text, 3); Grid.SetRow(_list, 3);
        _page = new() { RowDefinitions = { new() { Height = GridLength.Auto }, new() { Height = GridLength.Auto }, new() { Height = GridLength.Auto }, new() { Height = new(1, GridUnitType.Star) } }, Children = { bar, _title, _photos, _text, _list } };
        _page.PreviewKeyDown += (_, e) => { if (e.Key == VirtualKey.Escape) { e.Handled = true; Shut(); } };
        Content = _page;
        SetTitleBar(drag);

        _text.Edited += () => { if (!_loading) { Note.Content = _text.Text; Changed(); } };
        _text.PicturePasted += picture => _ = _main.AddPhotos(Note, [async () => await picture.OpenReadAsync()]);
        _text.Followed += at => _main.FollowFrom(Note, _text.Value.Text, at);
        _save.Tick += (_, _) => Save();
        _page.ActualThemeChanged += (_, _) => Dress();
        Activated += (_, e) => { if (e.WindowActivationState == WindowActivationState.Deactivated) Save(); };
        AppWindow.Closing += (_, e) => { e.Cancel = true; Shut(); };
        Dress();
        ShowNote();
    }

    private static Style Look(string key) => (Style)Application.Current.Resources[key];

    private TextBox Plain(string hint, double size)
    {
        var box = new TextBox { Style = _main.PlainBox, PlaceholderText = hint, FontSize = size, TextWrapping = TextWrapping.Wrap };
        foreach (var key in (string[])["TextControlBackgroundFocused", "TextControlBackgroundPointerOver"]) box.Resources[key] = new SolidColorBrush(Colors.Transparent);
        box.Resources["TextControlBorderThemeThicknessFocused"] = new Thickness(0);
        AutomationProperties.SetName(box, hint);
        return box;
    }

    /// <summary>Takes on the app's colours and the note's.</summary>
    internal void Dress()
    {
        if (_closed) return;
        _page.RequestedTheme = _main.Mode;
        var dark = _page.ActualTheme == ElementTheme.Dark;
        AppWindow.TitleBar.PreferredTheme = dark ? TitleBarTheme.Dark : TitleBarTheme.Light;
        foreach (var (key, brush) in (ReadOnlySpan<(string, string)>)[("Background", "ChipBrush"), ("Foreground", "TealBrush"), ("BorderBrush", "ChipBrush")])
            foreach (var state in (string[])["Checked", "CheckedPointerOver", "CheckedPressed"]) _top.Resources["ToggleButton" + key + state] = Palette.Theme(brush, dark);
        if (_top.IsChecked == true) { _top.IsChecked = false; _top.IsChecked = true; } // So it takes the new colours up.
        _page.Background = Palette.Brush(Note.Color, dark) ?? Palette.Theme("SheetBrush", dark);
    }

    // ---- The note --------------------------------------------------------------------------------

    /// <summary>What a list has in it, to see whether something else changed it.</summary>
    private string Listed => string.Join("\n", Note.Items.Select(i => $"{i.Id}{i.Checked}{i.Indent}{i.Text}"));

    private void ShowNote()
    {
        _loading = true;
        Title = Note.Title.Trim().Length > 0 ? Note.Title.Trim() : "Quick note";
        if (MainWindow.Typed(_title, Note.Title) != Note.Title || _title.Text.Length == 0) _title.Text = Note.Title;
        _text.Visibility = Note.IsChecklist ? Visibility.Collapsed : Visibility.Visible;
        _list.Visibility = Note.IsChecklist ? Visibility.Visible : Visibility.Collapsed;
        if (Note.IsChecklist) { if (_shown != Listed) ShowItems(); }
        else if (_text.Text != Note.Content) _text.Load(Note.Content, cursor: _text.Cursor);
        _photos.Visibility = Note.Photos.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        _photos.Text = Note.Photos.Count == 1 ? "1 photo, shown in Neatly" : $"{Note.Photos.Count} photos, shown in Neatly";
        _loading = false;
        Dress();
    }

    private void ShowItems(string? focus = null)
    {
        _items.Children.Clear();
        var dark = _page.ActualTheme == ElementTheme.Dark;
        foreach (var item in Note.Groups.OrderBy(g => g[0].Checked).SelectMany(g => g))
        {
            var tick = new CheckBox { IsChecked = item.Checked, MinWidth = 0, Padding = new(0), VerticalAlignment = VerticalAlignment.Top };
            AutomationProperties.SetName(tick, item.Text.Length > 0 ? item.Text : "List item");
            tick.Click += (_, _) => { CatchUp(); Note.Tick(item, tick.IsChecked == true); Changed(); ShowItems(); };
            var box = Plain("", 14);
            box.Padding = new(4, 5, 6, 6);
            (box.Text, box.Opacity, box.Tag) = (item.Text, item.Checked ? 0.55 : 1, item);
            AutomationProperties.SetName(box, "List item");
            box.TextChanged += (_, _) => { if (!_loading) TakeItem(box); };
            box.PreviewKeyDown += (_, e) =>
            {
                if (e.Key == VirtualKey.Enter) { e.Handled = true; CatchUp(); AddItem(item); }
                else if (e.Key == VirtualKey.Back && box.Text.Length == 0 && Note.Items.Count > 1)
                {
                    e.Handled = true; CatchUp();
                    var above = _items.Children.OfType<Grid>().Select(g => (ChecklistItem)((TextBox)g.Children[1]).Tag).TakeWhile(i => i.Id != item.Id).LastOrDefault();
                    Note.RemoveItem(item); Changed(); ShowItems(above?.Id ?? Note.Items[0].Id);
                }
            };
            Grid.SetColumn(box, 1);
            _items.Children.Add(new Grid { Margin = new(Math.Min(item.Indent, 2) * 22, 0, 0, 0), ColumnSpacing = 4, ColumnDefinitions = { new() { Width = new(32) }, new() { Width = new(1, GridUnitType.Star) } }, Children = { tick, box } });
            if (item.Id != focus) continue;
            void Ready(object s, RoutedEventArgs e) { box.Loaded -= Ready; box.Focus(FocusState.Programmatic); box.SelectionStart = box.Text.Length; }
            box.Loaded += Ready;
        }
        var add = new Button { Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 20, Children = { new FontIcon { Glyph = "\uE710", FontSize = 14 }, new TextBlock { Text = "Add item" } } }, Style = Look("SubtleButtonStyle"), Padding = new(3, 6, 12, 6) };
        add.Click += (_, _) => { CatchUp(); AddItem(null); };
        _items.Children.Add(add);
        _shown = Listed;
    }

    private void AddItem(ChecklistItem? after) { var made = Note.AddItem(after); Changed(); ShowItems(made.Id); }

    private void TakeTitle()
    {
        if (_loading || MainWindow.Typed(_title, Note.Title) is var now && now == Note.Title) return;
        Note.Title = now;
        Title = now.Trim().Length > 0 ? now.Trim() : "Quick note";
        Changed();
    }

    private void TakeItem(TextBox box)
    {
        var item = (ChecklistItem)box.Tag;
        if (Note.Items.FirstOrDefault(i => i.Id == item.Id) is not { } here || MainWindow.Typed(box, here.Text) is var now && now == here.Text) return;
        here.Text = now;
        _shown = Listed;
        Changed();
    }

    private void Changed() { _save.Stop(); _save.Start(); }

    /// <summary>Takes in typing Windows hasn't reported yet.</summary>
    private void CatchUp()
    {
        if (_loading || !_main.Has(Note)) return;
        TakeTitle();
        if (Note.IsChecklist) foreach (var g in _items.Children.OfType<Grid>().ToList()) TakeItem((TextBox)g.Children[1]); else _text.CatchUp();
    }

    internal void Save()
    {
        if (_closed) return;
        CatchUp();
        _save.Stop();
        if (Note.Dirty && _main.Has(Note)) _main.SaveFor(Note);
    }

    /// <summary>Something else may have changed the note, or taken it away.</summary>
    internal void Look()
    {
        if (_closed) return;
        if (!_main.Has(Note) || Note.IsTrashed) { Gone(); return; }
        CatchUp();
        if (Note.Title != MainWindow.Typed(_title, Note.Title) || (Note.IsChecklist ? _shown != Listed : _text.Text != Note.Content)) ShowNote();
        else
        {
            if (_photos.Visibility == Visibility.Visible != Note.Photos.Count > 0) ShowNote();
            Dress();
        }
    }

    // ---- The window --------------------------------------------------------------------------------

    internal void FocusText()
    {
        if (!Note.IsChecklist) _text.FocusText();
        else if (_items.Children.OfType<Grid>().FirstOrDefault()?.Children[1] is TextBox first) first.Focus(FocusState.Programmatic);
    }

    /// <summary>Saves the note and closes. False if it couldn't be saved.</summary>
    internal bool Shut()
    {
        if (_closed) return true;
        CatchUp();
        if (!_main.CloseFor(Note, _opened)) return false;
        Gone();
        return true;
    }

    /// <summary>Closes without saving.</summary>
    internal void LetGo() => Gone();

    private void Gone()
    {
        if (_closed) return;
        _closed = true;
        _save.Stop();
        _main.Forget(this);
        Close();
    }

    internal void Appear(int width, int height)
    {
        var handle = WinRT.Interop.WindowNative.GetWindowHandle(this);
        GetCursorPos(out var at);
        var area = DisplayArea.GetFromPoint(at, DisplayAreaFallback.Nearest).WorkArea;
        AppWindow.Move(new(area.X + area.Width / 2, area.Y + area.Height / 2)); // So its size is right for that screen.
        var scale = GetDpiForWindow(handle) / 96.0;
        var (w, h) = (Math.Min((int)(width * scale), area.Width), Math.Min((int)(height * scale), area.Height));
        if (AppWindow.Presenter is OverlappedPresenter p) (p.PreferredMinimumWidth, p.PreferredMinimumHeight) = ((int)(260 * scale), (int)(200 * scale));
        // In the corner, a little further in for each one that's already there.
        var step = (int)(32 * scale) * (_main.SmallCount - 1) % Math.Max(1, area.Height / 3);
        AppWindow.MoveAndResize(new(area.X + Math.Max(0, area.Width - w - (int)(24 * scale) - step), area.Y + Math.Max(0, area.Height - h - (int)(24 * scale) - step), w, h));
        ComeForward();
    }

    internal void ComeForward()
    {
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } p) p.Restore();
        Activate();
        _ = SetForegroundWindow(WinRT.Interop.WindowNative.GetWindowHandle(this));
    }

    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint window);
    [DllImport("user32.dll")] private static extern int SetForegroundWindow(nint window);
    [DllImport("user32.dll")] private static extern int GetCursorPos(out Windows.Graphics.PointInt32 at);

    // For the checks.
    internal string Seen => $"{_title.Text}|{(Note.IsChecklist ? string.Join(",", _items.Children.OfType<Grid>().Select(g => (((CheckBox)g.Children[0]).IsChecked == true ? "x" : "") + ((TextBox)g.Children[1]).Text)) : _text.Text)}";
    internal NoteEditor Text => _text;
    internal TextBox TitleText => _title;
    internal CheckBox TickAt(int i) => (CheckBox)((Grid)_items.Children[i]).Children[0];
    internal bool IsOnTop => AppWindow.Presenter is OverlappedPresenter { IsAlwaysOnTop: true };
}
