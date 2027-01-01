using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;
using Windows.System;
using Windows.UI;
using Path = Microsoft.UI.Xaml.Shapes.Path;

namespace NeatlyApp;

/// <summary>
/// A sketch pad over the window, for a mouse, a pen or a finger. What's drawn becomes a photo in the note, with the same
/// paper, inks and widths as on Android.
/// </summary>
internal sealed partial class SketchPad : UserControl
{
    private sealed record Stroke(List<Point> Points, Color Ink, double Width, Path Line);

    internal static readonly Color Paper = Color.FromArgb(255, 0xFF, 0xFC, 0xF7);
    private static readonly (string Name, Color Ink)[] Inks =
    [
        ("Black", Color.FromArgb(255, 0x1C, 0x1B, 0x1F)), ("Purple", Color.FromArgb(255, 0x67, 0x50, 0xA4)), ("Blue", Color.FromArgb(255, 0x1E, 0x66, 0xD0)), ("Green", Color.FromArgb(255, 0x1B, 0x8A, 0x5A)),
        ("Orange", Color.FromArgb(255, 0xE8, 0x71, 0x0A)), ("Red", Color.FromArgb(255, 0xD9, 0x30, 0x25)), ("Yellow", Color.FromArgb(255, 0xF2, 0xC2, 0x00)),
    ];
    private static readonly (string Name, double Size)[] Widths = [("Thin", 3), ("Medium", 7), ("Thick", 16)];
    private const double Margins = 24, EraserSize = 18;

    private readonly Canvas _ink = new() { Background = new SolidColorBrush(Paper) };
    private readonly Grid _sheet;
    private readonly StackPanel _hint;
    private readonly Button _undo, _redo, _clear, _add;
    private readonly List<RadioButton> _inkButtons = [], _widthButtons = [];
    private readonly ToggleButton _eraser;

    // Each change is a new list, so erasing and clearing can be undone as well as drawing.
    private List<Stroke> _strokes = [];
    private readonly Stack<List<Stroke>> _before = new(), _after = new();
    private (uint Pointer, Stroke? Stroke, bool Erasing, bool Erased)? _live;
    private Color _colour = Inks[0].Ink;
    private double _width = Widths[1].Size;

    /// <summary>Finished, with a picture of it, or null if there's nothing to keep.</summary>
    internal event Action<byte[]?>? Done;
    /// <summary>Asks whether to throw a drawing away.</summary>
    internal Func<Task<bool>> Discard = () => Task.FromResult(true);

    internal SketchPad(bool dark)
    {
        Button Tool(string glyph, string name, Action click)
        {
            var b = new Button { Content = new FontIcon { Glyph = glyph, FontSize = 16 }, Width = 40, Height = 36, Padding = new(0), Style = Look("SubtleButtonStyle") };
            ToolTipService.SetToolTip(b, name);
            AutomationProperties.SetName(b, name);
            b.Click += (_, _) => click();
            return b;
        }
        var close = Tool("\uE711", "Close (Esc)", () => _ = Close());
        _undo = Tool("\uE7A7", "Undo (Ctrl+Z)", Undo);
        _redo = Tool("\uE7A6", "Redo (Ctrl+Y)", Redo);
        _clear = Tool("\uE74D", "Clear", () => Change([]));
        _add = new() { Content = "Add to note", Style = Look("AccentButtonStyle"), Padding = new(18, 7, 18, 7) };
        _add.Click += async (_, _) => await Finish();

        var title = new TextBlock { Text = "Sketch", Style = Look("TitleText"), FontSize = 20, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetHeadingLevel(title, Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel.Level1);
        var top = new Grid { Padding = new(12, 4, 16, 10), ColumnSpacing = 8, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto }, new() { Width = GridLength.Auto }, new() { Width = GridLength.Auto }, new() { Width = GridLength.Auto } } };
        foreach (var (e, i) in ((FrameworkElement[])[close, title, _undo, _redo, _clear, _add]).Select((e, i) => (e, i))) { Grid.SetColumn(e, i); top.Children.Add(e); }

        _hint = new() { Spacing = 8, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, IsHitTestVisible = false, Children = {
            new FontIcon { Glyph = "\uED63", FontSize = 36, Foreground = new SolidColorBrush(Color.FromArgb(255, 0x7A, 0x74, 0x84)) },
            new TextBlock { Text = "Draw anything", Style = Look("BodyText"), FontSize = 16, Foreground = new SolidColorBrush(Color.FromArgb(255, 0x6E, 0x68, 0x78)) } } };
        _sheet = new() { Margin = new(16, 0, 16, 0), CornerRadius = (CornerRadius)Application.Current.Resources["OverlayCornerRadius"], BorderThickness = new(1), BorderBrush = Palette.Theme("CardStrokeBrush", dark), Children = { _ink, _hint } };
        AutomationProperties.SetName(_ink, "Paper");
        Grid.SetRow(_sheet, 1);

        // Radio buttons, so the arrow keys go through them and a screen reader says which is chosen.
        var tools = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4, HorizontalAlignment = HorizontalAlignment.Center, Padding = new(16, 10, 16, 14) };
        foreach (var (name, ink) in Inks) tools.Children.Add(Pick(_inkButtons, "ink", name, new Ellipse { Width = 22, Height = 22, Fill = new SolidColorBrush(ink), Stroke = Palette.Theme(dark ? "QuietBrush" : "CardStrokeBrush", dark), StrokeThickness = 1 }, () => _colour = ink));
        tools.Children.Add(Line(dark));
        foreach (var (name, size) in Widths) tools.Children.Add(Pick(_widthButtons, "width", name, new Ellipse { Width = size + 3, Height = size + 3, Fill = Palette.Theme("QuietBrush", dark) }, () => _width = size));
        tools.Children.Add(Line(dark));
        _eraser = new() { Content = new FontIcon { Glyph = "\uE75C", FontSize = 16 }, Width = 40, Height = 40, Padding = new(0) };
        ToolTipService.SetToolTip(_eraser, "Eraser");
        AutomationProperties.SetName(_eraser, "Eraser");
        tools.Children.Add(_eraser);
        var shelf = new ScrollViewer { Content = tools, HorizontalScrollMode = ScrollMode.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto, VerticalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled };
        Grid.SetRow(shelf, 2);
        (_inkButtons[0].IsChecked, _widthButtons[1].IsChecked) = (true, true);

        Content = new Grid { RowDefinitions = { new() { Height = GridLength.Auto }, new() { Height = new(1, GridUnitType.Star) }, new() { Height = GridLength.Auto } }, Children = { top, _sheet, shelf } };
        _ink.PointerPressed += OnPressed;
        _ink.PointerMoved += OnMoved;
        _ink.PointerReleased += (_, e) => { if (e.Pointer.PointerId == _live?.Pointer) { Track(e.GetIntermediatePoints(_ink)); End(); } };
        _ink.PointerCaptureLost += (_, e) => { if (e.Pointer.PointerId == _live?.Pointer) End(); };
        TabFocusNavigation = KeyboardNavigationMode.Cycle;
        PreviewKeyDown += (_, e) => e.Handled = Key(e.Key, MainWindow.IsHeld(VirtualKey.Control), MainWindow.IsHeld(VirtualKey.Shift));
        Loaded += (_, _) => _inkButtons[0].Focus(FocusState.Programmatic);
        Show();
    }

    private static Style Look(string key) => (Style)Application.Current.Resources[key];
    private static Border Line(bool dark) => new() { Width = 1, Height = 24, Margin = new(8, 0, 8, 0), Background = Palette.Theme("CardStrokeBrush", dark) };

    private RadioButton Pick(List<RadioButton> group, string groupName, string name, UIElement picture, Action chosen)
    {
        // The whole button shows that it's chosen, rather than a dot beside it.
        var b = new RadioButton { GroupName = "sketch-" + groupName, Content = picture, Style = Look("SketchChoice") };
        ToolTipService.SetToolTip(b, name);
        AutomationProperties.SetName(b, name);
        b.Checked += (_, _) => { chosen(); if (_eraser != null) _eraser.IsChecked = false; };
        b.Click += (_, _) => _eraser!.IsChecked = false;
        group.Add(b);
        return b;
    }

    internal bool Key(VirtualKey key, bool ctrl, bool shift)
    {
        if (key == VirtualKey.Escape) { _ = Close(); return true; }
        if (ctrl && key == VirtualKey.Z) { if (shift) Redo(); else Undo(); return true; }
        if (ctrl && key == VirtualKey.Y) { Redo(); return true; }
        return false;
    }

    // ---- Drawing ---------------------------------------------------------------------------------

    private void OnPressed(object sender, PointerRoutedEventArgs e)
    {
        var at = e.GetCurrentPoint(_ink);
        if (_live != null || e.Pointer.PointerDeviceType == PointerDeviceType.Mouse && !at.Properties.IsLeftButtonPressed || !_ink.CapturePointer(e.Pointer)) return;
        e.Handled = true;
        Begin(e.Pointer.PointerId, at.Position, _eraser.IsChecked == true || at.Properties.IsEraser);
    }

    private void OnMoved(object sender, PointerRoutedEventArgs e)
    {
        if (e.Pointer.PointerId != _live?.Pointer) return;
        e.Handled = true;
        Track(e.GetIntermediatePoints(_ink));
    }

    // The newest comes first.
    private void Track(IList<PointerPoint> points) { for (var i = points.Count - 1; i >= 0; i--) Move(points[i].Position); }

    private void Begin(uint pointer, Point at, bool erasing)
    {
        if (erasing) { _live = (pointer, null, true, false); Move(at); return; }
        var figure = new PathFigure { StartPoint = at, IsFilled = false };
        var line = new Path
        {
            Data = new PathGeometry { Figures = { figure } }, Stroke = new SolidColorBrush(_colour), StrokeThickness = _width, IsHitTestVisible = false,
            StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round, StrokeLineJoin = PenLineJoin.Round,
        };
        figure.Segments.Add(new LineSegment { Point = new(at.X + 0.01, at.Y) }); // A dot, if it goes no further.
        _ink.Children.Add(line);
        _live = (pointer, new([at], _colour, _width, line), false, false);
        _hint.Visibility = Visibility.Collapsed;
    }

    private void Move(Point to)
    {
        if (_live is not { } live) return;
        if (live.Erasing)
        {
            bool Hit(Stroke s)
            {
                var reach = EraserSize + s.Width / 2;
                return s.Points.Count == 1 ? Near(s.Points[0], s.Points[0], to, reach) : s.Points.Zip(s.Points.Skip(1)).Any(p => Near(p.First, p.Second, to, reach));
            }
            if (_strokes.FindLastIndex(s => Hit(s)) is not (>= 0 and var hit)) return;
            if (!live.Erased) { _before.Push(_strokes); _after.Clear(); _live = live with { Erased = true }; } // All it rubs out in one go is one step to undo.
            _strokes = [.. _strokes.Where((_, i) => i != hit)];
            Show();
            return;
        }
        var points = live.Stroke!.Points;
        var last = points[^1];
        if (Math.Abs(last.X - to.X) + Math.Abs(last.Y - to.Y) < 0.5) return;
        points.Add(to);
        // Curves through the middle of each pair of points, so it's smooth. The last bit is straight until there's more.
        var segments = ((PathGeometry)live.Stroke.Line.Data).Figures[0].Segments;
        segments.RemoveAt(segments.Count - 1);
        segments.Add(new QuadraticBezierSegment { Point1 = last, Point2 = new((last.X + to.X) / 2, (last.Y + to.Y) / 2) });
        segments.Add(new LineSegment { Point = to });
    }

    private static bool Near(Point a, Point b, Point p, double reach)
    {
        double dx = b.X - a.X, dy = b.Y - a.Y, length = dx * dx + dy * dy;
        var t = length == 0 ? 0 : Math.Clamp(((p.X - a.X) * dx + (p.Y - a.Y) * dy) / length, 0, 1);
        double x = a.X + t * dx - p.X, y = a.Y + t * dy - p.Y;
        return x * x + y * y < reach * reach;
    }

    private void End()
    {
        var live = _live;
        _live = null;
        if (live?.Stroke is { } stroke) Change([.. _strokes, stroke]);
        _ink.ReleasePointerCaptures();
    }

    private void Change(List<Stroke> to)
    {
        if (to.Count == 0 && _strokes.Count == 0) return;
        _before.Push(_strokes);
        _after.Clear();
        _strokes = to;
        Show();
    }

    internal void Undo() { if (_live == null && _before.TryPop(out var was)) { _after.Push(_strokes); _strokes = was; Show(); } }
    internal void Redo() { if (_live == null && _after.TryPop(out var next)) { _before.Push(_strokes); _strokes = next; Show(); } }

    private void Show()
    {
        for (var i = _ink.Children.Count - 1; i >= 0; i--) if (!_strokes.Any(s => s.Line == _ink.Children[i])) _ink.Children.RemoveAt(i);
        for (var i = 0; i < _strokes.Count; i++) if (i >= _ink.Children.Count || _ink.Children[i] != _strokes[i].Line) _ink.Children.Insert(i, _strokes[i].Line);
        (_undo.IsEnabled, _redo.IsEnabled) = (_before.Count > 0, _after.Count > 0);
        _clear.IsEnabled = _add.IsEnabled = _strokes.Count > 0;
        _hint.Visibility = _strokes.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>Draws a line, for the checks.</summary>
    internal void Draw(IReadOnlyList<Point> points, int ink = 0, int width = 1, bool erase = false)
    {
        (_inkButtons[ink].IsChecked, _widthButtons[width].IsChecked) = (true, true);
        Begin(1, points[0], erase);
        foreach (var p in points.Skip(1)) Move(p);
        End();
    }

    internal int Count => _strokes.Count;

    // ---- Finishing -------------------------------------------------------------------------------

    internal async Task Close()
    {
        if (_live != null) return;
        if (_strokes.Count == 0 || await Discard()) Done?.Invoke(null);
    }

    private bool _finishing;
    internal async Task Finish()
    {
        if (_finishing || _live != null || _strokes.Count == 0) return;
        _finishing = true;
        try
        {
            // Only what's drawn, with an edge round it, so a small doodle isn't a large white page.
            double left = _strokes.Min(s => s.Points.Min(p => p.X) - s.Width), top = _strokes.Min(s => s.Points.Min(p => p.Y) - s.Width);
            double right = _strokes.Max(s => s.Points.Max(p => p.X) + s.Width), bottom = _strokes.Max(s => s.Points.Max(p => p.Y) + s.Width);
            (left, top, right, bottom) = (Math.Max(0, left - Margins), Math.Max(0, top - Margins), Math.Min(_ink.ActualWidth, right + Margins), Math.Min(_ink.ActualHeight, bottom + Margins));
            var (pixels, width, height) = await Picture.Of(_ink);
            var scale = width / _ink.ActualWidth;
            int x = (int)(left * scale), y = (int)(top * scale), w = Math.Clamp((int)((right - left) * scale), 1, width - x), h = Math.Clamp((int)((bottom - top) * scale), 1, height - y);
            var cut = new byte[w * h * 4];
            for (var row = 0; row < h; row++) System.Buffer.BlockCopy(pixels, ((y + row) * width + x) * 4, cut, row * w * 4, w * 4);
            Done?.Invoke(await Picture.Png(cut, w, h));
        }
        finally { _finishing = false; }
    }
}

/// <summary>Makes pictures of things in the window.</summary>
internal static class Picture
{
    internal static async Task<(byte[] Pixels, int Width, int Height)> Of(UIElement what, int width = 0)
    {
        var target = new RenderTargetBitmap();
        if (width > 0) await target.RenderAsync(what, width, 0); else await target.RenderAsync(what);
        return ((await target.GetPixelsAsync()).ToArray(), target.PixelWidth, target.PixelHeight);
    }

    internal static async Task<byte[]> Png(byte[] pixels, int width, int height)
    {
        using var output = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, output);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied, (uint)width, (uint)height, 96, 96, pixels);
        await encoder.FlushAsync();
        var bytes = new byte[output.Size];
        output.Seek(0);
        await output.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        return bytes;
    }
}
