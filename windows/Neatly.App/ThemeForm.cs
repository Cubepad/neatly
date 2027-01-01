using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Foundation;
using Windows.UI;

namespace NeatlyApp;

/// <summary>Makes a colour theme from two sliders. Every one is readable, because only the hue and how strong it is can change.</summary>
internal sealed partial class ThemeForm : StackPanel
{
    private readonly string _key;
    private readonly Slider _hue, _strength;
    private readonly TextBox _name;
    private readonly Grid _pictures = new() { ColumnSpacing = 10, ColumnDefinitions = { new() { Width = new(1, GridUnitType.Star) }, new() { Width = new(1, GridUnitType.Star) } } };
    private bool _named;

    internal ThemeForm(ColourTheme? from)
    {
        (_key, _named) = (from?.Key ?? "my-" + Guid.NewGuid().ToString("N"), from != null);
        (Width, Spacing) = (400, 14);
        _hue = Coloured(0, 360, from?.Hue ?? 285, "Colour", [.. Enumerable.Range(0, 13).Select(i => Palette.Tone(i * 30, 0.15, 65))]);
        _strength = Coloured(2, 20, (from?.Chroma ?? 0.14) * 100, "Strength", []);
        _name = new() { Header = "Name", MaxLength = 24, Text = from?.Name ?? "" };
        _name.TextChanged += (_, _) => { if (_name.FocusState != FocusState.Unfocused) _named = _name.Text.Trim().Length > 0; };
        var surprise = new Button { Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { new FontIcon { Glyph = "\uE8B1", FontSize = 14 }, new TextBlock { Text = "Surprise me" } } } };
        surprise.Click += (_, _) => Set(Random.Shared.Next(360), Random.Shared.Next(5, 20));
        foreach (var e in (UIElement[])[_pictures, Under(_hue), Under(_strength), surprise, _name]) Children.Add(e);
        Show();
    }

    internal void Set(double hue, double strength) => (_hue.Value, _strength.Value) = (hue, strength);

    internal ColourTheme Theme => new(_key, _name.Text.Trim() is { Length: > 0 } n ? n : Suggested, _hue.Value % 360, _strength.Value / 100);

    // The same names as Android suggests.
    private string Suggested => (_hue.Value % 360) switch
    {
        < 20 => "Ruby", < 45 => "Coral", < 75 => "Amber", < 110 => "Citrus", < 150 => "Fern", < 185 => "Jade", < 215 => "Teal", < 255 => "Ocean", < 285 => "Indigo", < 315 => "Violet", < 345 => "Fuchsia", _ => "Ruby",
    } + (_strength.Value < 5 ? " Mist" : _strength.Value > 17 ? " Pop" : "");

    private void Show()
    {
        if (_name == null) return; // Still being made.
        if (!_named) _name.Text = Suggested;
        Back(_strength, [Palette.Tone(_hue.Value, 0.02, 60), Palette.Tone(_hue.Value, 0.2, 60)]);
        _pictures.Children.Clear();
        foreach (var dark in (bool[])[false, true])
        {
            var picture = new StackPanel { Spacing = 6, Children = { Picture(Theme, dark, 96), new TextBlock { Text = dark ? "Dark" : "Light", Style = (Style)Application.Current.Resources["SmallText"], HorizontalTextAlignment = TextAlignment.Center } } };
            Grid.SetColumn(picture, dark ? 1 : 0);
            _pictures.Children.Add(picture);
        }
    }

    /// <summary>A slider along a band of colours.</summary>
    private Slider Coloured(double least, double most, double now, string name, Color[] colours)
    {
        var s = new Slider { Minimum = least, Maximum = most, Value = now, StepFrequency = most > 100 ? 1 : 0.5, LargeChange = most > 100 ? 15 : 2, IsThumbToolTipEnabled = false };
        foreach (var key in (string[])["SliderTrackFill", "SliderTrackValueFill"]) foreach (var state in (string[])["", "PointerOver", "Pressed", "Disabled"]) s.Resources[key + state] = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        AutomationProperties.SetName(s, name);
        s.Tag = new Border { Height = 10, CornerRadius = new(5), VerticalAlignment = VerticalAlignment.Center };
        if (colours.Length > 0) Back(s, colours);
        s.ValueChanged += (_, _) => Show();
        return s;
    }

    private static void Back(Slider s, Color[] colours)
    {
        var band = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 0) };
        for (var i = 0; i < colours.Length; i++) band.GradientStops.Add(new() { Color = colours[i], Offset = (double)i / (colours.Length - 1) });
        ((Border)s.Tag).Background = band;
    }

    private static StackPanel Under(Slider s) => new() { Children = { new TextBlock { Text = AutomationProperties.GetName(s), Style = (Style)Application.Current.Resources["BodyText"] }, new Grid { Children = { (Border)s.Tag, s } } } };

    /// <summary>A little picture of the window in a theme's colours.</summary>
    internal static Border Picture(ColourTheme theme, bool dark, double height = 62)
    {
        var (desk, card, strong, soft, quiet) = Themes.Sample(theme, dark);
        static Border Bar(Color c, double width, double tall) => new() { Background = new SolidColorBrush(c), Width = width, Height = tall, CornerRadius = new(tall / 2), HorizontalAlignment = HorizontalAlignment.Left };
        var small = (CornerRadius)Application.Current.Resources["ControlCornerRadius"];
        var page = new Border { Background = new SolidColorBrush(card), CornerRadius = small, Width = height * 0.84, Padding = new(8, 9, 8, 8), Child = new StackPanel { Spacing = 5, Children = { Bar(strong, height * 0.48, 5), Bar(quiet, height * 0.58, 3), Bar(quiet, height * 0.39, 3) } } };
        return new()
        {
            Background = new SolidColorBrush(desk), CornerRadius = small, Height = height, Padding = new(8), BorderThickness = new(1), BorderBrush = Palette.Theme("CardStrokeBrush", dark),
            Child = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Center, Children = { page, new Border { Background = new SolidColorBrush(soft), CornerRadius = small, Width = 26, Height = 26, VerticalAlignment = VerticalAlignment.Bottom, Child = new FontIcon { Glyph = "\uE70F", FontSize = 11, Foreground = new SolidColorBrush(strong) } } } },
        };
    }
}
