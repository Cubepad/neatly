using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Windows.UI;
using Windows.UI.ViewManagement;

namespace NeatlyApp;

/// <summary>A colour theme. Hue and chroma are the ones in Palettes.kt, so each looks the same as on Android.</summary>
internal sealed record ColourTheme(string Key, string Name, double Hue, double Chroma);

/// <summary>
/// Neatly's colour themes. Changing theme recolours the brushes in Theme.xaml, and the few of Windows' own that show
/// the accent colour, so everything already on screen changes with them. High contrast is left alone.
/// </summary>
internal static class Themes
{
    public static readonly ColourTheme[] All =
    [
        new("Neatly", "Neatly", 182, 0.115), new("DeepPurple", "Deep Purple", 295, 0.17), new("Orchid", "Orchid", 330, 0.16), new("Ocean", "Ocean", 245, 0.13), new("Lagoon", "Lagoon", 205, 0.10),
        new("Forest", "Forest", 150, 0.12), new("Ember", "Ember", 45, 0.15), new("Rose", "Rose", 10, 0.15), new("Graphite", "Graphite", 285, 0.025),
        new("Windows", "Windows colour", 0, 0), // Whatever's chosen in Windows' settings, as Wallpaper is on Android.
    ];

    private static readonly UISettings Windows = new();
    /// <summary>Raised on another thread when Windows' own colours change.</summary>
    public static event Action? WindowsColoursChanged;
    static Themes() => Windows.ColorValuesChanged += (_, _) => WindowsColoursChanged?.Invoke();

    /// <summary>These and your own, with Windows' colour last.</summary>
    public static IEnumerable<ColourTheme> With(IEnumerable<ColourTheme> mine) => [.. All[..^1], .. mine, All[^1]];
    public static ColourTheme Find(string? key) => All.FirstOrDefault(t => t.Key == key) ?? All[0];

    /// <summary>The theme's colours at a Material tone, from 0 (black) to 100 (white).</summary>
    private sealed class Tones(ColourTheme theme)
    {
        private readonly (double Hue, double Chroma) _from = theme.Key == "Windows" ? Palette.HueOf(Windows.GetColorValue(UIColorType.Accent)) : (theme.Hue, theme.Chroma);
        private readonly bool _purple = theme.Key == "DeepPurple"; // Tuned by hand on Android, in Color.kt.

        private Color At(double share, double tone, double most = 1) => Palette.Tone(_from.Hue, Math.Min(_from.Chroma * share, most), tone);
        private Color Tuned(uint purple, Color other) => _purple ? Color.FromArgb(255, (byte)(purple >> 16), (byte)(purple >> 8), (byte)purple) : other;

        public Color Main(double tone) => tone switch { 10 => Tuned(0x21005E, At(1, 10)), 30 => Tuned(0x5232AE, At(1, 30)), 40 => Tuned(0x5E35B1, At(1, 40)), 80 => Tuned(0xD0BCFF, At(1, 80)), 90 => Tuned(0xE9DDFF, At(1, 90)), _ => At(1, tone) };
        public Color Soft(double tone) => tone switch { 10 => Tuned(0x22134A, At(0.4, 10)), 30 => Tuned(0x4A3B74, At(0.4, 30)), 90 => Tuned(0xE3D7FB, At(0.4, 90)), _ => At(0.4, tone) };
        public Color Grey(double tone) => At(0.08, tone, 0.012);
        public Color Quiet(double tone) => At(0.18, tone, 0.03);
        /// <summary>Behind everything in light themes: tinted a little more than Android's, because there's more of it.</summary>
        public Color Desk(double tone) => At(0.13, tone, 0.02);
    }

    private static Color Fade(Color c, byte alpha) => Color.FromArgb(alpha, c.R, c.G, c.B);

    private static Dictionary<string, Color> Brushes(Tones t, bool dark, bool black)
    {
        var none = Color.FromArgb(255, 0, 0, 0);
        var c = dark ? new Dictionary<string, Color>
        {
            ["DeskBrush"] = black ? none : Fade(t.Grey(6), 0xE6), ["DeskSolidBrush"] = black ? none : t.Grey(6),
            ["CardBrush"] = t.Grey(black ? 11 : 15), ["CardStrokeBrush"] = Fade(t.Soft(90), 0x14), ["SheetBrush"] = t.Grey(black ? 6 : 12),
            ["MintBrush"] = t.Main(30), ["MintHoverBrush"] = t.Main(35), ["MintPressBrush"] = t.Main(26), ["OnMintBrush"] = t.Main(90),
            ["SoftBrush"] = t.Soft(30), ["SoftHoverBrush"] = t.Soft(35), ["OnSoftBrush"] = t.Soft(90), ["TealBrush"] = t.Main(80),
            ["ChipBrush"] = Fade(t.Grey(90), 0x1F), ["HoverBrush"] = Fade(t.Soft(90), 0x14), ["QuietBrush"] = t.Quiet(80),
        } : new Dictionary<string, Color>
        {
            ["DeskBrush"] = Fade(t.Desk(93), 0xD9), ["DeskSolidBrush"] = t.Desk(94.5),
            ["CardBrush"] = t.Grey(100), ["CardStrokeBrush"] = Fade(t.Main(40), 0x1A), ["SheetBrush"] = t.Grey(100),
            ["MintBrush"] = t.Main(90), ["MintHoverBrush"] = t.Main(85), ["MintPressBrush"] = t.Main(80), ["OnMintBrush"] = t.Main(10),
            ["SoftBrush"] = t.Soft(90), ["SoftHoverBrush"] = t.Soft(87), ["OnSoftBrush"] = t.Soft(10), ["TealBrush"] = t.Main(40),
            ["ChipBrush"] = Fade(t.Grey(10), 0x14), ["HoverBrush"] = Fade(t.Main(40), 0x0F), ["QuietBrush"] = t.Quiet(30),
        };
        // Parts of Windows' controls that use the same colours.
        foreach (var (theirs, ours) in (ReadOnlySpan<(string, string)>)[
            ("NavigationViewItemBackgroundSelected", "SoftBrush"), ("NavigationViewItemBackgroundSelectedPointerOver", "SoftHoverBrush"), ("NavigationViewItemBackgroundSelectedPressed", "SoftBrush"),
            ("NavigationViewItemForegroundSelected", "OnSoftBrush"), ("NavigationViewItemForegroundSelectedPointerOver", "OnSoftBrush"), ("NavigationViewItemForegroundSelectedPressed", "OnSoftBrush"),
            ("SelectorBarItemBackgroundSelected", "SoftBrush"), ("SelectorBarItemForegroundSelected", "OnSoftBrush"), ("SelectorBarItemBackground", "ChipBrush"),
            ("SplitButtonBackground", "MintBrush"), ("SplitButtonBackgroundPointerOver", "MintHoverBrush"), ("SplitButtonBackgroundPressed", "MintPressBrush"),
            ("SplitButtonForeground", "OnMintBrush"), ("SplitButtonForegroundPointerOver", "OnMintBrush"), ("SplitButtonForegroundPressed", "OnMintBrush"),
            ("SplitButtonForegroundSecondary", "OnMintBrush"), ("SplitButtonForegroundSecondaryPressed", "OnMintBrush")]) c[theirs] = c[ours];
        return c;
    }

    public static void Apply(ColourTheme theme, bool black)
    {
        var t = new Tones(theme);
        var accents = new Dictionary<string, Color>
        {
            ["SystemAccentColor"] = t.Main(50), ["SystemAccentColorDark1"] = t.Main(40), ["SystemAccentColorDark2"] = t.Main(35), ["SystemAccentColorDark3"] = t.Main(30),
            ["SystemAccentColorLight1"] = t.Main(70), ["SystemAccentColorLight2"] = t.Main(80), ["SystemAccentColorLight3"] = t.Main(90),
        };
        var ours = Application.Current.Resources.MergedDictionaries[^1];
        // Windows makes its brushes from these the first time they're needed. The ones it has already made are changed below.
        foreach (var (key, colour) in accents) Application.Current.Resources[key] = colour;
        foreach (var dark in (bool[])[false, true])
        {
            var brushes = (ResourceDictionary)ours.ThemeDictionaries[dark ? "Default" : "Light"];
            foreach (var (key, colour) in Brushes(t, dark, black)) if (brushes[key] is SolidColorBrush b) b.Color = colour;

            var main = accents[dark ? "SystemAccentColorLight2" : "SystemAccentColorDark1"];
            void Set(string key, Color colour) { if (Palette.Theme(key, dark, evenInHighContrast: true) is SolidColorBrush b) b.Color = colour; }
            foreach (var key in (string[])["AccentFillColorDefaultBrush", "AccentFillColorSecondaryBrush", "AccentFillColorTertiaryBrush", "AccentTextFillColorTertiaryBrush", "SystemFillColorAttentionBrush"]) Set(key, main);
            Set("AccentFillColorSelectedTextBackgroundBrush", accents["SystemAccentColor"]);
            Set("AccentTextFillColorPrimaryBrush", accents[dark ? "SystemAccentColorLight3" : "SystemAccentColorDark2"]);
            Set("AccentTextFillColorSecondaryBrush", accents[dark ? "SystemAccentColorLight3" : "SystemAccentColorDark3"]);
            // The line under a text box that's being typed in. Its first stop is the accent colour.
            if (Palette.Theme("TextControlElevationBorderFocusedBrush", dark, evenInHighContrast: true) is LinearGradientBrush { GradientStops: [var line, ..] }) line.Color = main;
        }
    }

    /// <summary>What a theme looks like, for choosing one.</summary>
    public static (Color Desk, Color Card, Color Strong, Color Soft, Color Quiet) Sample(ColourTheme theme, bool dark)
    {
        var c = Brushes(new(theme), dark, false);
        return (c["DeskSolidBrush"], c["CardBrush"], c["TealBrush"], c["MintBrush"], Fade(c["QuietBrush"], 0x80));
    }
}
