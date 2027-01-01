using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>Labels' names, colours and icons, and choosing colours in general.</summary>
public sealed partial class MainWindow
{
    /// <summary>The ten colours as dots to click. <paramref name="chosen"/> says which have a tick.</summary>
    private VariableSizedWrapGrid Dots(Func<string, bool> chosen, Action<string> click, Func<string, Brush?>? fill = null)
    {
        var grid = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, MaximumRowsOrColumns = 5, ItemWidth = 44, ItemHeight = 44 };
        Action mark = () => { };
        foreach (var (key, name, _, _) in Palette.Colors)
        {
            var spot = new Ellipse { Fill = (fill ?? (k => Palette.Brush(k, Dark)))(key) ?? Themed("ControlFillColorDefaultBrush") };
            var tick = new FontIcon { Glyph = "\uE73E", FontSize = 14 };
            var b = new Button { Content = new Grid { Width = 28, Height = 28, Children = { spot, tick } }, Width = 40, Height = 40, Padding = new(0), Style = (Style)Application.Current.Resources["SubtleButtonStyle"] };
            ToolTipService.SetToolTip(b, name);
            mark += () =>
            {
                var on = chosen(key);
                (spot.Stroke, spot.StrokeThickness) = (Themed(on ? "AccentFillColorDefaultBrush" : "ControlStrongStrokeColorDefaultBrush"), on ? 2 : 1);
                tick.Visibility = on ? Visibility.Visible : Visibility.Collapsed;
                AutomationProperties.SetName(b, on ? name + ", selected" : name);
            };
            b.Click += (_, _) => { click(key); mark(); };
            grid.Children.Add(b);
        }
        mark();
        return grid;
    }

    /// <summary>Asks for a label's name, colour and icon, then makes it or changes <paramref name="label"/>.</summary>
    private async Task EditLabel(Label? label)
    {
        var (content, name, read) = LabelForm(label);
        var dialog = new ContentDialog { Title = label == null ? "New label" : "Edit label", Content = content, PrimaryButtonText = label == null ? "Add" : "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary };
        void Check()
        {
            var other = Store.FindLabel(name.Text);
            dialog.IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(name.Text) && (other == null || other == label);
            name.Description = other != null && other != label ? "There's already a label with this name." : null;
        }
        name.TextChanged += (_, _) => Check();
        Check();
        if (await Show(dialog) != ContentDialogResult.Primary) return;
        var (color, icon) = read();
        if (Try(() => { if (label == null) Store.AddLabel(name.Text, color, icon); else if (Store.LabelById(label.Id) == label) Store.EditLabel(label, name.Text, color, icon); })) { BuildNav(); Refresh(); ShowState(); }
    }

    /// <summary>What's in that dialog. <c>Read</c> gives the colour and icon, or null for one that wasn't changed.</summary>
    internal (StackPanel Content, TextBox Name, Func<(string? Color, string? Icon)> Read) LabelForm(Label? label)
    {
        var (color, icon) = (label?.Color ?? "default", LabelIcons.All.Contains(label?.Icon) ? label!.Icon! : LabelIcons.Default);
        string? newColor = null, newIcon = null;
        var name = new TextBox { Text = label?.Name ?? "", PlaceholderText = "Name", MaxLength = 40 };
        AutomationProperties.SetName(name, "Label name");
        name.SelectAll();
        var icons = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, MaximumRowsOrColumns = 8, ItemWidth = 42, ItemHeight = 42 };
        Action mark = () => { };
        foreach (var key in LabelIcons.All)
        {
            var b = new ToggleButton { Width = 38, Height = 38, Padding = new(0) };
            AutomationProperties.SetName(b, LabelLook.Of(key).Name);
            ToolTipService.SetToolTip(b, LabelLook.Of(key).Name);
            // A chosen button is the accent colour, and a label's own colour wouldn't show on that.
            mark += () => { b.IsChecked = key == icon; b.Content = LabelLook.Icon(key, key == icon ? null : color, Root.ActualTheme == ElementTheme.Dark, 18); };
            b.Click += (_, _) => { newIcon = icon = key; mark(); };
            icons.Children.Add(b);
        }
        mark();
        TextBlock Heading(string text) => new() { Text = text, Style = (Style)Application.Current.Resources["SmallText"], Margin = new(0, 14, 0, 4) };
        var colours = Dots(k => k == color, k => { newColor = color = k; mark(); }, k => Palette.LabelFill(k, Dark));
        colours.MaximumRowsOrColumns = 10; (colours.ItemWidth, colours.ItemHeight) = (34, 40);
        foreach (var b in colours.Children.OfType<Button>()) b.Width = 34;
        return (new StackPanel { Width = 340, Children = { name, Heading("Colour"), colours, Heading("Icon"), icons } }, name, () => (newColor, newIcon));
    }

    private async Task DeleteLabel(Label label)
    {
        if (!await Ask($"Delete \u201C{label.Name}\u201D?", "Notes with this label are kept.", "Delete")) return;
        if (!Try(() => Store.DeleteLabel(label))) return;
        var here = _label == label.Id;
        if (here) (_section, _label) = (Section.Notes, null);
        _filters = _filters with { Labels = _filters.Labels.Where(l => l != label.Id).ToHashSet() };
        BuildNav();
        Refresh(afresh: here);
        ShowState();
    }
}
