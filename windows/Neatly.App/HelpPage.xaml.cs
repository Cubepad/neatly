using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace NeatlyApp;

/// <summary>What Neatly can do and how, as on Android but for a mouse and keyboard.</summary>
public sealed partial class HelpPage : UserControl
{
    private static readonly (string Glyph, string Title, string[] Text)[] All =
    [
        ("\uE70F", "Writing", ["Neatly saves as you type, so there's no save button.", "The bar under a note makes text bold, highlighted, a heading or a list. You can also type * and a space for a list, or 1. and a space for a numbered one.", "Open a note's \u22EF menu for Version history, which has earlier versions of its text.", "Paste or drop a picture on a note to add it, or choose Draw a sketch in the \u22EF menu."]),
        ("\uE9D5", "Checklists", ["To make a note a checklist, or a checklist a note, choose Turn into in its ⋯ menu.", "Press Enter for a new item, Tab to put it under the one above, and Ctrl+Enter to tick it.", "Drag an item by the handle on its left. Its sub-items come along.", "The \u22EF beside an item sets a due date. The note's own \u22EF menu sorts the list, unticks everything or removes what's completed."]),
        ("\uEB9F", "Photos", ["Add photos with the picture button on a note, or paste them or drop them on it. Click one to see it full size.", "The first photo is the one on the note\u2019s card. To use another one, right-click it and choose Make cover photo."]),
        ("\uEA8F", "Reminders", ["Use the bell on a note and pick a time, or type one: \u201Ctomorrow 6pm\u201D, \u201Cin 20 min\u201D, \u201Cevery monday 8am\u201D.", "Reminders work while Neatly is closed. If your PC was off, you'll see them when you sign in."]),
        ("\uE71C", "Finding notes", ["Search looks through your notes, lists, labels and the archive. The funnel beside it narrows that down.", "Labels can have a colour and an icon: right-click one in the menu. A note can have several.", "Type [[ in a note to link to another one. Hold Ctrl and click a link to open it."]),
        ("\uE8B3", "Several notes at once", ["Hold Ctrl and click cards to select them, or Shift to select everything up to one. Then pin, colour, label, merge or delete them together."]),
        ("\uE8A7", "Quick notes and notes on top", ["Press Ctrl+Alt+N in any app to write a quick note, as long as Neatly is open. Esc saves and closes it. You can choose another shortcut in Settings, or none.", "\u201CKeep on top\u201D in a note's \u22EF menu gives it a small window of its own that stays above your other windows. Its pin lets others cover it again."]),
        ("\uE72E", "Locked notes", ["Choose Lock in a note's \u22EF menu. It moves to Locked, which opens with Windows Hello: your face, fingerprint or PIN.", "Locked notes are encrypted and lock again when you leave them for a few minutes or lock your PC.", "They don't sync and aren't in backups, so a locked note is only on this PC.", "The first time, you get a recovery code. Keep it somewhere safe: if your Windows PIN is reset, it's the only way back in."]),
        ("\uE895", "Sync", ["Sync in the menu keeps your notes the same on your phone and PC, through your own Google Drive or a folder. They're encrypted before they leave your PC.", "Sync isn't a backup: deleting a note on one device deletes it on the others."]),
        ("\uE777", "Backups", ["Settings can save a backup every day or week, locked with a password you choose. Without that password it can't be opened.", "Backups open on Android too. They don't have your photos or locked notes."]),
        ("\uE72D", "Sharing", ["Share as a picture, in a note's \u22EF menu, makes a picture of it to copy, save or send."]),
        ("\uEA18", "Your privacy", ["There are no ads or tracking, and your notes are encrypted on this PC.", "To show a preview of a link, Neatly opens that page, so the website can tell someone did. You can turn previews off in Settings, or for one note."]),
    ];

    private static readonly (string Keys, string Does)[] Shortcuts =
    [
        ("Ctrl + N", "New note"), ("Ctrl + Shift + N", "New checklist"), ("Ctrl + Alt + N", "Quick note, from any app"),
        ("Alt + Left, Alt + Right", "Back and forward"), ("Esc", "Close the open note"), ("F9", "Show or hide the note beside the list"),
        ("Ctrl + F", "Find in the open note, or search everything"), ("Ctrl + H", "Find and replace"),
        ("Ctrl + B, I, U", "Bold, italic, underline"), ("Ctrl + K", "Link to a note"), ("Ctrl + Z, Ctrl + Y", "Undo, redo"),
        ("Tab, Shift + Tab", "Make an item a sub-item, or a normal one again"), ("Alt + Up, Alt + Down", "Move an item"), ("Ctrl + Enter", "Tick an item, or open a link"),
        ("Delete", "Move the selected note to the trash"), ("F1", "Help"),
    ];

    public HelpPage()
    {
        InitializeComponent();
        static Style Look(string key) => (Style)Application.Current.Resources[key];
        foreach (var (glyph, title, text) in All)
        {
            var words = new StackPanel { Spacing = 10 };
            foreach (var t in text) words.Children.Add(new TextBlock { Text = t, Style = Look("BodyText"), IsTextSelectionEnabled = true });
            Topics.Children.Add(new Expander
            {
                Header = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 14, Padding = new(0, 14, 0, 14), Children = { new FontIcon { Glyph = glyph, FontSize = 18 }, new TextBlock { Text = title, Style = Look("BodyText"), FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center } } },
                Content = words, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch,
            });
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(Topics.Children[^1], title);
        }
        foreach (var (keys, does) in Shortcuts)
        {
            var (what, which) = (new TextBlock { Text = does, Style = Look("BodyText") }, new TextBlock { Text = keys, Style = Look("QuietText") });
            Grid.SetColumn(what, 1);
            Keys.Children.Add(new Grid { Padding = new(0, 6, 0, 6), ColumnSpacing = 18, ColumnDefinitions = { new() { Width = new(200) }, new() { Width = new(1, GridUnitType.Star) } }, Children = { which, what } });
        }
    }

    internal void OpenFirst() => ((Expander)Topics.Children[0]).IsExpanded = true;
    internal double TopicsLeft => Topics.TransformToVisual(this).TransformPoint(new()).X;
}
