using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>What a checklist item is moved by.</summary>
internal sealed partial class Grip : Grid
{
    public Grip()
    {
        ProtectedCursor = InputSystemCursor.Create(InputSystemCursorShape.SizeNorthSouth);
        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        ManipulationMode = Microsoft.UI.Xaml.Input.ManipulationModes.None; // Or touch would scroll the page.
        Children.Add(new FontIcon { Glyph = "\uE76F", FontSize = 12 });
        AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw); // Alt+Up and Alt+Down do the same.
    }
}

/// <summary>
/// A checklist item in the open note. Rows stay the same while the list changes around them, so ticking, moving and
/// sync don't interrupt typing. <see cref="MainWindow"/> decides what they do.
/// </summary>
internal sealed partial class ItemRow : Grid
{
    public const double GripWidth = 26, Step = 28;

    public ChecklistItem Item { get; private set; }
    public string Id { get; }
    public Grip Handle { get; } = new() { Width = GripWidth, Height = 34, VerticalAlignment = VerticalAlignment.Top, Opacity = Faint, OpacityTransition = new() };
    public CheckBox Check { get; } = new() { Padding = new(8, 6, 0, 0), MinWidth = 0, VerticalAlignment = VerticalAlignment.Top };
    public TextBox Box { get; }
    public Button DueChip { get; } = new() { Visibility = Visibility.Collapsed, Margin = new(10, 0, 0, 6) };
    public Button More { get; } = new() { Content = new FontIcon { Glyph = "\uE712", FontSize = 14 }, Width = 32, Height = 32, Padding = new(0), VerticalAlignment = VerticalAlignment.Top, Opacity = 0, OpacityTransition = new() };
    private const double Faint = 0.35;
    private readonly Border _lift = new() { Visibility = Visibility.Collapsed, BorderThickness = new(1), Shadow = new ThemeShadow(), Translation = new(0, 0, 16) };
    private readonly ResourceDictionary _looks;
    private bool _over, _within;
    private string _seen = "";

    public ItemRow(ChecklistItem item, ResourceDictionary looks)
    {
        (Item, Id, _looks) = (item, item.Id, looks);
        Box = new() { Style = (Style)looks["PlainTextBox"], OpacityTransition = new(), Text = item.Text };
        More.Style = (Style)Application.Current.Resources["SubtleButtonStyle"];
        _lift.Style = (Style)looks["LiftedItem"];
        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent); // So all of it notices the pointer.
        foreach (var w in (GridLength[])[GridLength.Auto, GridLength.Auto, new(1, GridUnitType.Star), GridLength.Auto]) ColumnDefinitions.Add(new() { Width = w });
        var text = new StackPanel { Children = { Box, DueChip } };
        SetColumnSpan(_lift, 4); SetColumn(Check, 1); SetColumn(text, 2); SetColumn(More, 3);
        foreach (var e in (UIElement[])[_lift, Handle, Check, text, More]) Children.Add(e);
        AutomationProperties.SetName(Box, "List item");
        AutomationProperties.SetName(More, "Item options");
        ToolTipService.SetToolTip(More, "Item options");
        PointerEntered += (_, _) => { _over = true; Hint(); };
        PointerExited += (_, _) => { _over = false; Hint(); };
        GotFocus += (_, _) => { _within = true; Hint(); };
        LostFocus += (_, _) => { _within = false; Hint(); };
    }

    /// <summary>The handle and the options only stand out on the row you're using.</summary>
    private void Hint() { Handle.Opacity = _over ? 1 : Faint; More.Opacity = _over || _within ? 1 : 0; }

    /// <summary>Shows an item as it is now.</summary>
    public void Show(ChecklistItem item, bool locked, double size)
    {
        Item = item;
        if (Typed != item.Text) { var at = Box.SelectionStart; Box.Text = item.Text; Box.SelectionStart = Math.Min(at, Box.Text.Length); }
        _seen = Box.Text;
        Box.IsReadOnly = locked;
        Box.FontSize = size;
        Box.PlaceholderText = item.Indent > 0 ? "Sub-item" : "List item";
        Box.Opacity = item.Checked ? 0.55 : 1;
        Check.IsChecked = item.Checked;
        Check.IsEnabled = !locked;
        Handle.Visibility = locked || item.Checked && item.Indent == 0 ? Visibility.Collapsed : Visibility.Visible;
        More.Visibility = locked ? Visibility.Collapsed : Visibility.Visible;
        Margin = new(item.Indent * Step + (Handle.Visibility == Visibility.Visible ? 0 : GripWidth), 0, 0, 0);
        DueChip.Visibility = item.Due == null ? Visibility.Collapsed : Visibility.Visible;
        DueChip.IsHitTestVisible = DueChip.IsTabStop = !locked;
        if (item.Due is { } due)
        {
            var late = !item.Checked && Times.DaysUntil(due) < 0;
            DueChip.Style = (Style)_looks[late ? "LateChip" : !item.Checked && Times.DaysUntil(due) <= 1 ? "SoonChip" : "DueChip"];
            DueChip.Content = late ? $"Overdue, {Times.DueInLine(due)}" : $"Due {Times.DueInLine(due)}";
        }
        SayName();
    }

    /// <summary>What's in the box, with the line endings the note uses. Text boxes change those, and that isn't an edit.</summary>
    public string Typed => MainWindow.Typed(Box, Item.Text);

    /// <summary>Takes in typing Windows hasn't reported yet. True if there was any.</summary>
    public bool TakeIn()
    {
        // Only what's been typed: the item itself may have changed since it was last shown.
        if (Box.IsReadOnly || Box.Text == _seen) return false;
        _seen = Box.Text;
        if (Typed is var now && now == Item.Text) return false;
        Item.Text = now;
        SayName();
        return true;
    }

    private void SayName() => AutomationProperties.SetName(Check, Item.Text.Length > 0 ? Item.Text : "List item");

    /// <summary>Lifts the row off the page, along with the ones below it that it's taking, which make it this tall.</summary>
    public void Lift(Brush paper, double tall)
    {
        Colour(paper);
        _lift.Margin = new(0, 0, 0, ActualHeight - tall);
        _lift.Visibility = Visibility.Visible;
    }
    public void Colour(Brush paper) => _lift.Background = paper;
    public void Settle() => _lift.Visibility = Visibility.Collapsed;
}
