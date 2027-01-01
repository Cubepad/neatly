using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>A label as it's shown on a note, or how many more there are.</summary>
public sealed partial record LabelChip(string Name, string Glyph, Brush? Fill, Brush? Tint)
{
    public FontFamily Font => LabelLook.FontOf(Glyph);
    public Visibility HasIcon => Glyph.Length > 0 ? Visibility.Visible : Visibility.Collapsed;

    internal static LabelChip Of(Label label, bool dark) =>
        new(label.Name, LabelLook.Of(label.Icon).Glyph, Palette.LabelFill(label.Color, dark) ?? Palette.Theme("ChipBrush", dark), Palette.LabelTint(label.Color, dark) ?? Palette.Theme("TextFillColorPrimaryBrush", dark));

    internal static LabelChip More(int count, bool dark) => new($"+{count}", "", Palette.Theme("ChipBrush", dark), null);
}

/// <summary>Windows' own icon for each of <see cref="LabelIcons"/>.</summary>
internal static class LabelLook
{
    private static readonly FontFamily Icons = new("Segoe Fluent Icons"), Symbols = new("Segoe UI Symbol");
    /// <summary>Windows' icons don't have paw prints, but another of its fonts does.</summary>
    public static FontFamily FontOf(string glyph) => glyph.Length > 1 ? Symbols : Icons;

    /// <summary>The icon, and what screen readers call it. One this version doesn't know looks like a plain label.</summary>
    public static (string Glyph, string Name) Of(string? key) => key switch
    {
        "star" => ("\uE734", "Star"), "heart" => ("\uEB51", "Heart"), "flag" => ("\uE7C1", "Flag"), "home" => ("\uE80F", "Home"), "work" => ("\uE821", "Work"),
        "school" => ("\uE7BE", "School"), "book" => ("\uE736", "Book"), "idea" => ("\uEA80", "Idea"), "person" => ("\uE77B", "Person"), "people" => ("\uE716", "People"),
        "money" => ("\uE8C7", "Money"), "shopping" => ("\uE7BF", "Shopping"), "food" => ("\uED56", "Food"), "coffee" => ("\uEC32", "Coffee"), "travel" => ("\uE709", "Travel"),
        "car" => ("\uE804", "Car"), "calendar" => ("\uE787", "Calendar"), "fitness" => ("\uE805", "Fitness"), "health" => ("\uE95E", "Health"), "music" => ("\uE8D6", "Music"),
        "film" => ("\uE8B2", "Film"), "camera" => ("\uE722", "Camera"), "game" => ("\uE7FC", "Game"), "code" => ("\uE943", "Code"), "tools" => ("\uE90F", "Tools"),
        "nature" => ("\uE8BE", "Nature"), "pet" => ("\U0001F43E", "Pet"), "globe" => ("\uE774", "Globe"), "key" => ("\uE8D7", "Key"),
        _ => ("\uE8EC", "Label"),
    };

    public static FontIcon Icon(string? icon, string? color, bool dark, double size = 16)
    {
        var i = new FontIcon { Glyph = Of(icon).Glyph, FontFamily = FontOf(Of(icon).Glyph), FontSize = size };
        if (Palette.LabelTint(color, dark) is { } tint) i.Foreground = tint;
        return i;
    }

    /// <summary>A label's icon and name, for a tick box or a button.</summary>
    public static StackPanel Named(Label label, bool dark) => new()
    {
        Orientation = Orientation.Horizontal, Spacing = 8,
        Children = { Icon(label.Icon, label.Color, dark), new TextBlock { Text = label.Name, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 170 } },
    };
}
