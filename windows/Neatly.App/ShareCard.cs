using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Neatly.Core;
using Windows.UI;
using Windows.UI.Text;

namespace NeatlyApp;

/// <summary>A note laid out to be shared as a picture.</summary>
internal static class ShareCard
{
    internal const int Width = 440;

    /// <summary>Short enough to look good as a picture? Android has the same limits.</summary>
    internal static bool Fits(Note n)
    {
        if (n.IsBlank) return false;
        if (n.IsChecklist) return n.Items.Count(i => i.Text.Trim().Length > 0) is >= 1 and <= 25;
        var text = RichText.Strip(n.Content);
        return text.Length <= 1200 && text.Count(c => c == '\n') < 40;
    }

    private static SolidColorBrush Black(bool dark) => new(dark ? Color.FromArgb(255, 0xF2, 0xF4, 0xF3) : Color.FromArgb(255, 0x1A, 0x1C, 0x1B));
    private static Style Look(string key) => (Style)Application.Current.Resources[key];

    internal static FrameworkElement Of(Note note, IEnumerable<Label> labels, BitmapImage? photo, bool dark, bool backdrop, bool date)
    {
        Brush Ink(string key) => key == "InkBrush" ? Black(dark) : Palette.Theme(key, dark)!;
        var round = (CornerRadius)Application.Current.Resources["OverlayCornerRadius"];
        var words = new StackPanel { Padding = new(24, photo == null ? 24 : 14, 24, 20) };
        if (note.Title.Trim().Length > 0) words.Children.Add(new TextBlock { Text = note.Title.Trim(), Style = Look("TitleText"), FontSize = 24, LineHeight = 30, TextWrapping = TextWrapping.Wrap, Foreground = Ink("InkBrush"), Margin = new(0, 0, 0, 10) });
        if (note.IsChecklist)
        {
            var groups = note.Groups.Select(g => g.Where(i => i.Text.Trim().Length > 0).ToList()).Where(g => g.Count > 0).ToList();
            foreach (var item in groups.OrderBy(g => g[0].Checked).SelectMany(g => g))
            {
                var row = new Grid { ColumnSpacing = 10, Margin = new(item.Indent > 0 ? 26 : 0, 3, 0, 3), ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } } };
                row.Children.Add(new Border
                {
                    Width = 18, Height = 18, CornerRadius = new(4), VerticalAlignment = VerticalAlignment.Top, Margin = new(0, 2, 0, 0), BorderThickness = new(item.Checked ? 0 : 1.5), BorderBrush = Ink("QuietBrush"), Background = item.Checked ? Ink("TealBrush") : null,
                    Child = item.Checked ? new FontIcon { Glyph = "\uE73E", FontSize = 11, Foreground = Ink("CardBrush") } : null,
                });
                var text = new TextBlock { Text = item.Text.Trim(), Style = Look("BodyText"), FontSize = 15, LineHeight = 22, TextWrapping = TextWrapping.Wrap, Foreground = Ink(item.Checked ? "QuietBrush" : "InkBrush"), TextDecorations = item.Checked ? TextDecorations.Strikethrough : TextDecorations.None };
                Grid.SetColumn(text, 1);
                row.Children.Add(text);
                if (item is { Checked: false, Due: { } due })
                {
                    var when = new TextBlock { Text = Times.Due(due), Style = Look("SmallText"), Foreground = Ink("TealBrush"), Margin = new(0, 4, 0, 0) };
                    Grid.SetColumn(when, 2);
                    row.Children.Add(when);
                }
                words.Children.Add(row);
            }
        }
        else if (note.Content.Trim().Length > 0) foreach (var line in Lines(note.Content.Trim(), dark)) words.Children.Add(line);

        var names = labels.ToList();
        if (names.Count > 0)
        {
            var chips = new StackPanel { Spacing = 6, Margin = new(0, 14, 0, 0) };
            StackPanel? row = null; double used = 0;
            foreach (var l in names.Select(l => LabelChip.Of(l, dark)))
            {
                var chip = new Border { Background = l.Fill, CornerRadius = (CornerRadius)Application.Current.Resources["ControlCornerRadius"], Padding = new(8, 3, 8, 4), Child = new TextBlock { Text = l.Name, Style = Look("SmallText"), Foreground = Ink("InkBrush"), TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 200 } };
                chip.Measure(new(double.PositiveInfinity, double.PositiveInfinity));
                if (row == null || used + chip.DesiredSize.Width > Width - 120) { chips.Children.Add(row = new() { Orientation = Orientation.Horizontal, Spacing = 6 }); used = 0; }
                row.Children.Add(chip);
                used += chip.DesiredSize.Width + 6;
            }
            words.Children.Add(chips);
        }

        var foot = new Grid { Margin = new(0, 18, 0, 0), ColumnSpacing = 8, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } } };
        foot.Children.Add(new Image { Source = new BitmapImage(new(System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "Logo.png"))), Width = 20, Height = 20 });
        var name = new TextBlock { Text = "Neatly", Style = Look("TitleText"), FontSize = 14, LineHeight = 20, Foreground = Ink("TealBrush"), VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(name, 1);
        foot.Children.Add(name);
        if (date)
        {
            var when = new TextBlock { Text = $"{Times.Here(note.UpdatedAt):d MMM yyyy}", Style = Look("SmallText"), Foreground = Ink("QuietBrush"), VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(when, 2);
            foot.Children.Add(when);
        }
        words.Children.Add(foot);

        var card = new StackPanel { Background = Palette.Brush(note.Color, dark) ?? Ink("CardBrush"), CornerRadius = round };
        if (photo != null)
        {
            var ratio = Math.Clamp(photo.PixelHeight > 0 ? (double)photo.PixelWidth / photo.PixelHeight : 4 / 3.0, 0.8, 2.4);
            card.Children.Add(new Border { Margin = new(8, 8, 8, 0), Height = ((backdrop ? Width - 56 : Width) - 16) / ratio, CornerRadius = (CornerRadius)Application.Current.Resources["ControlCornerRadius"], Background = new ImageBrush { ImageSource = photo, Stretch = Stretch.UniformToFill } });
        }
        card.Children.Add(words);
        return new Border
        {
            Width = Width, RequestedTheme = dark ? ElementTheme.Dark : ElementTheme.Light, CornerRadius = round, Padding = new(backdrop ? 28 : 0), Child = card,
            Background = backdrop ? Ink("SoftBrush") : null,
        };
    }

    /// <summary>The note's text as it looks in the editor, a block for each line.</summary>
    private static IEnumerable<FrameworkElement> Lines(string text, bool dark)
    {
        var parsed = RichText.Parse(text);
        var at = 0;
        foreach (var raw in text.Split('\n'))
        {
            var (start, end) = (at, at + raw.Length);
            at = end + 1;
            var formats = parsed.Spans.Where(s => s.Start < end && s.End > start || s.Start == start && s.End == end).ToList();
            bool Is(Fmt f) => formats.Any(s => s.Fmt == f);
            var (heading, sub, quote, item) = (Is(Fmt.Heading), Is(Fmt.Subheading), Is(Fmt.Quote), Is(Fmt.Bullet) || Is(Fmt.Numbered));
            var block = new TextBlock
            {
                Style = Look(heading || sub ? "TitleText" : "BodyText"), FontSize = heading ? 21 : sub ? 18 : 15, LineHeight = heading ? 28 : sub ? 25 : 22, TextWrapping = TextWrapping.Wrap,
                Foreground = quote ? Palette.Theme("QuietBrush", dark) : Black(dark), Margin = new(item ? 14 : 0, heading || sub ? 6 : 0, 0, 0), FontStyle = quote ? FontStyle.Italic : FontStyle.Normal,
            };
            // A run for each stretch that's formatted alike.
            for (var i = start; i < end;)
            {
                HashSet<Fmt> Here(int p) => [.. formats.Where(s => s.Start <= p && p < s.End).Select(s => s.Fmt)];
                var now = Here(i);
                var hidden = parsed.Hidden[i];
                var j = i + 1;
                while (j < end && !(quote && i == start) && parsed.Hidden[j] == hidden && Here(j).SetEquals(now)) j++;
                if (!hidden && !(quote && i == start)) // A line beside a quote stands for its mark.
                {
                    var run = new Run { Text = new string([.. Enumerable.Range(i, j - i).Select(p => parsed.Swaps.TryGetValue(p, out var c) ? c : text[p])]).TrimEnd('\r') };
                    if (now.Contains(Fmt.Bold)) run.FontWeight = FontWeights.Bold;
                    if (now.Contains(Fmt.Italic)) run.FontStyle = FontStyle.Italic;
                    if (now.Contains(Fmt.Code)) run.FontFamily = new("Consolas");
                    run.TextDecorations = (now.Contains(Fmt.Underline) ? TextDecorations.Underline : TextDecorations.None) | (now.Contains(Fmt.Strike) ? TextDecorations.Strikethrough : TextDecorations.None);
                    if (now.Contains(Fmt.Highlight) || now.Contains(Fmt.Code))
                    {
                        var from = block.Inlines.OfType<Run>().Sum(r => r.Text.Length);
                        block.TextHighlighters.Add(new() { Background = now.Contains(Fmt.Highlight) ? new SolidColorBrush(dark ? Color.FromArgb(255, 107, 87, 0) : Color.FromArgb(255, 255, 236, 140)) : Palette.Theme("ChipBrush", dark), Foreground = Black(dark), Ranges = { new() { StartIndex = from, Length = run.Text.Length } } });
                    }
                    block.Inlines.Add(run);
                }
                i = j;
            }
            if (block.Inlines.Count == 0) block.Text = " ";
            yield return quote ? new Border { BorderThickness = new(3, 0, 0, 0), BorderBrush = Palette.Theme("TealBrush", dark), Padding = new(11, 0, 0, 0), Child = block } : block;
        }
    }
}
