using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Windows.UI;

namespace NeatlyApp;

/// <summary>Note colours, worked out exactly as in Color.kt and Palettes.kt so a note looks the same on both.</summary>
internal static class Palette
{
    public static readonly (string Key, string Name, double Hue, double Chroma)[] Colors =
    [
        ("default", "Default", 0, 0), ("lavender", "Lavender", 305, 0.06), ("grape", "Grape", 303, 0.12), ("orchid", "Orchid", 330, 0.08), ("rose", "Rose", 10, 0.08),
        ("peach", "Peach", 50, 0.08), ("butter", "Butter", 95, 0.08), ("mint", "Mint", 160, 0.07), ("sky", "Sky", 240, 0.07), ("storm", "Storm", 260, 0.025),
    ];

    private static readonly Dictionary<(string, bool), SolidColorBrush> Brushes = [];
    private static readonly Windows.UI.ViewManagement.AccessibilitySettings Accessibility = new();

    public static bool HighContrast => Accessibility.HighContrast;

    /// <summary>Null for the default colour, and in high contrast, where Windows picks the colours.</summary>
    public static Brush? Brush(string key, bool dark)
    {
        var c = Colors.FirstOrDefault(c => c.Key == key);
        if (c.Chroma == 0 || HighContrast) return null;
        if (Brushes.TryGetValue((key, dark), out var brush)) return brush;
        return Brushes[(key, dark)] = new(dark ? Tone(c.Hue, c.Chroma * 0.75, 27) : Tone(c.Hue, c.Chroma, 91));
    }

    // A label's colour has to show on a note of the same colour, so these are stronger than the notes' own. The same as in Color.kt.

    /// <summary>For a label's icon. Null if it has no colour, and in high contrast.</summary>
    public static Brush? LabelTint(string? key, bool dark) => Strong(key, dark, "tint", c => Tone(c.Hue, Math.Max(c.Chroma * 1.6, 0.04), dark ? 78 : 44));

    /// <summary>Behind a label's name.</summary>
    public static Brush? LabelFill(string? key, bool dark) => Strong(key, dark, "fill", c => Tone(c.Hue, c.Chroma * (dark ? 0.9 : 1.1), dark ? 36 : 83));

    private static Brush? Strong(string? key, bool dark, string kind, Func<(string Key, string Name, double Hue, double Chroma), Color> tone)
    {
        var c = Colors.FirstOrDefault(c => c.Key == key);
        if (c.Chroma == 0 || HighContrast) return null;
        return Brushes.TryGetValue((kind + key, dark), out var brush) ? brush : Brushes[(kind + key, dark)] = new(tone(c));
    }

    /// <summary>A brush from Theme.xaml or Windows' own, for this window's theme. Resources looked up in code follow the app's.</summary>
    public static Brush? Theme(string key, bool dark, bool evenInHighContrast = false)
    {
        foreach (var from in Application.Current.Resources.MergedDictionaries.Reverse())
            if (from.ThemeDictionaries.TryGetValue(HighContrast && !evenInHighContrast ? "HighContrast" : dark ? "Default" : "Light", out var d) && d is ResourceDictionary r && r.TryGetValue(key, out var b)) return b as Brush;
        return null;
    }

    /// <summary>A colour's hue and chroma: the reverse of <see cref="Tone"/>.</summary>
    public static (double Hue, double Chroma) HueOf(Color c)
    {
        static double Linear(byte v) => v / 255.0 is var x && x <= 0.04045 ? x / 12.92 : Math.Pow((x + 0.055) / 1.055, 2.4);
        double r = Linear(c.R), g = Linear(c.G), b = Linear(c.B);
        double l = Math.Cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b), m = Math.Cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b), s = Math.Cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        double x = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s, y = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
        return (Math.Atan2(y, x) * 180 / Math.PI, Math.Min(Math.Sqrt(x * x + y * y), 0.17));
    }

    public static Color Tone(double hue, double chroma, double tone)
    {
        var l = (tone + 16) / 116; var h = hue * Math.PI / 180;
        var rgb = Rgb(l, chroma * Math.Cos(h), chroma * Math.Sin(h));
        for (var i = 0; i < 24 && rgb.Any(v => v is < -0.0005 or > 1.0005); i++) { chroma *= 0.85; rgb = Rgb(l, chroma * Math.Cos(h), chroma * Math.Sin(h)); }
        var c = rgb.Select(v => Math.Clamp(v, 0, 1)).Select(v => v <= 0.0031308 ? 12.92 * v : 1.055 * Math.Pow(v, 1 / 2.4) - 0.055).Select(v => (byte)Math.Round(v * 255)).ToArray();
        return Color.FromArgb(255, c[0], c[1], c[2]);
    }

    private static double[] Rgb(double l, double a, double b)
    {
        var x = Math.Pow(l + 0.3963377774 * a + 0.2158037573 * b, 3); var y = Math.Pow(l - 0.1055613458 * a - 0.0638541728 * b, 3); var z = Math.Pow(l - 0.0894841775 * a - 1.2914855480 * b, 3);
        return [4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z, -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z, -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z];
    }
}
