using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>Starting notes from a template, and making your own.</summary>
public sealed partial class MainWindow
{
    private async void OnNewFromTemplate(object sender, RoutedEventArgs e)
    {
        Template? chosen = null;
        var dialog = new ContentDialog { Title = "New from a template", CloseButtonText = "Cancel" };
        dialog.Content = new ScrollViewer { Content = TemplateCards(t => { chosen = t; dialog.Hide(); }), MaxHeight = 480, Margin = new(0, 0, -16, 0), Padding = new(0, 0, 16, 0) };
        await Show(dialog);
        if (chosen != null) New(chosen);
    }

    /// <summary>A card for each template: your own first, then Neatly's.</summary>
    internal StackPanel TemplateCards(Action<Template> pick)
    {
        var panel = new StackPanel { Width = 440, Spacing = 8 };
        Fill();
        return panel;

        void Fill(Template? deleted = null, Action? putBack = null)
        {
            panel.Children.Clear();
            var mine = Store.Templates;
            TextBlock Heading(string text, double above) => new() { Text = text, Style = (Style)Application.Current.Resources["SmallText"], Margin = new(0, above, 0, 0) };
            if (deleted != null)
            {
                var undo = new HyperlinkButton { Content = "Undo", Padding = new(8, 4, 8, 4) };
                undo.Click += (_, _) => { if (Try(putBack!)) Fill(); };
                panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4, Children = { new TextBlock { Text = $"\u201C{deleted.Name}\u201D deleted", VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 340 }, undo } });
            }
            if (mine.Count > 0) { panel.Children.Add(Heading("Yours", 0)); panel.Children.Add(Cards(mine)); panel.Children.Add(Heading("From Neatly", 8)); }
            panel.Children.Add(Cards(Template.BuiltIn));
        }

        Grid Cards(IReadOnlyList<Template> templates)
        {
            var grid = new Grid { ColumnSpacing = 8, RowSpacing = 8, ColumnDefinitions = { new() { Width = new(1, GridUnitType.Star) }, new() { Width = new(1, GridUnitType.Star) } } };
            for (var i = 0; i < templates.Count; i++)
            {
                if (i % 2 == 0) grid.RowDefinitions.Add(new() { Height = GridLength.Auto });
                var card = Card(templates[i]);
                Grid.SetRow(card, i / 2); Grid.SetColumn(card, i % 2);
                grid.Children.Add(card);
            }
            return grid;
        }

        Grid Card(Template t)
        {
            var words = new StackPanel { Spacing = 2, Children =
            {
                new TextBlock { Text = t.Name, Style = (Style)Application.Current.Resources["TitleText"], FontSize = 15, TextTrimming = TextTrimming.CharacterEllipsis, TextWrapping = TextWrapping.NoWrap },
                new TextBlock { Text = t.Blurb, Style = (Style)Application.Current.Resources["SmallText"], TextTrimming = TextTrimming.CharacterEllipsis, TextWrapping = TextWrapping.NoWrap },
            } };
            var b = new Button
            {
                Content = words, Padding = new(14, 12, t.Id != null ? 40 : 14, 13), HorizontalAlignment = HorizontalAlignment.Stretch, VerticalAlignment = VerticalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left,
                CornerRadius = (CornerRadius)Application.Current.Resources["OverlayCornerRadius"],
            };
            // The button's own colours for when it's hovered or pressed would hide the template's.
            if (Palette.Brush(t.Color, Dark) is { } fill) foreach (var state in (string[])["", "PointerOver", "Pressed"]) b.Resources["ButtonBackground" + state] = fill;
            AutomationProperties.SetName(b, $"{t.Name}, {t.Blurb}");
            b.Click += (_, _) => pick(t);
            var card = new Grid { Children = { b } };
            if (t.Id == null) return card;
            var delete = new Button { Content = new FontIcon { Glyph = "\uE74D", FontSize = 14 }, Width = 32, Height = 32, Padding = new(0), Margin = new(0, 0, 6, 0), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center, Style = (Style)Application.Current.Resources["SubtleButtonStyle"] };
            ToolTipService.SetToolTip(delete, "Delete template");
            AutomationProperties.SetName(delete, $"Delete the template {t.Name}");
            delete.Click += (_, _) => { Action putBack = () => { }; if (Try(() => putBack = Store.DeleteTemplate(t))) Fill(t, putBack); };
            card.Children.Add(delete);
            return card;
        }
    }

    internal void New(Template template) => New(label => Store.Create(template, label));

    private async void OnSaveTemplate(object sender, RoutedEventArgs e)
    {
        if (_note is not { IsBlank: false } note) return;
        SaveNow();
        var name = new TextBox { Text = Name(note) is var n && n.Length > 80 ? n[..80] : n, MaxLength = 80, Header = "Name" };
        name.SelectAll();
        var dialog = new ContentDialog
        {
            Title = "Save as a template", PrimaryButtonText = "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary,
            Content = new StackPanel { Width = 360, Spacing = 14, Children = { new TextBlock { Text = "Start new notes from this one. Photos and reminders aren't included" + (note.IsChecklist ? ", and items start unticked." : "."), TextWrapping = TextWrapping.Wrap }, name } },
        };
        name.TextChanged += (_, _) => dialog.IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(name.Text);
        if (await Show(dialog) == ContentDialogResult.Primary) KeepTemplate(note, name.Text);
    }

    internal void KeepTemplate(Note note, string name)
    {
        Template? kept = null;
        if (!Try(() => kept = Store.SaveTemplate(note, name))) return;
        Say(kept != null ? "Saved as a template. Find it under New, then New from a template." : $"You already have {NoteStore.MaxTemplates} templates. Delete one first.");
    }
}
