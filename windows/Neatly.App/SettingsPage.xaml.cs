using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace NeatlyApp;

/// <summary>The choices from Android's Settings that make sense here, plus how the window is laid out. Each one applies at once.</summary>
public sealed partial class SettingsPage : UserControl
{
    private MainWindow _window = null!;
    private Settings _settings = null!;
    private bool _filling;

    public SettingsPage()
    {
        InitializeComponent();
        ActualThemeChanged += (_, _) => ShowTiles();
    }

    internal void Attach(MainWindow window, Settings settings) => (_window, _settings) = (window, settings);

    /// <summary>Fills the page in. Called each time it's shown, because some of this can be changed elsewhere too.</summary>
    internal void Update()
    {
        _filling = true;
        foreach (var p in (StackPanel[])[Colours, Layout, Writing, Notes]) p.Children.Clear();

        Colours.Children.Add(Row("\uE706", "Light or dark", "Follow Windows, or always use one.", Choice(["Same as Windows", "Light", "Dark"], (int)_settings.Mode, i => { _settings.Mode = (ElementTheme)i; _ = _window.ChangeColours(Colours); })));
        Colours.Children.Add(Row("\uE708", "Pure black", "Use a black background in the dark theme.", Switch(_settings.PureBlack, on => { _settings.PureBlack = on; _ = _window.ChangeColours(Colours); })));

        var share = Amount(Settings.LeastShare / 10, Settings.MostShare / 10, 5, _settings.NoteShare / 10, v => $"{v}%", v => { _settings.NoteShare = v * 10; _settings.Save(); _window.LayOut(); });
        share.IsEnabled = _settings.NoteBeside;
        Layout.Children.Add(Row("\uF0E2", "Note cards", "How many sit side by side. If there isn't room for two, you'll see one.", Choice(["Two columns", "One column", "As many as fit"], (int)_settings.Cards, i => { _settings.Cards = (CardLayout)i; _window.LayOut(); })));
        Layout.Children.Add(Row("\uE8A4", "Preview length", "How many lines of a note its card shows.", Amount(2, 14, 1, _settings.PreviewLines, v => $"{v} lines", v => { _settings.PreviewLines = v; _window.LayOut(); })));
        Layout.Children.Add(Row("\uE8A0", "Open notes beside the list", "Turn this off to hide the editing page. Notes then open over the list, and Esc goes back. F9 switches too.", Switch(_settings.NoteBeside, on => { share.IsEnabled = on; _window.PutBeside(on); })));
        Layout.Children.Add(Row("\uE740", "Width of the open note", "You can also drag the space between the list and the note. Double-click it to go back to half.", share));

        Writing.Children.Add(Row("\uE8E9", "Text size", "For the text of the note you're writing.", Amount(85, 135, 5, _settings.TextSize, v => $"{v}%", v => { _settings.TextSize = v; _window.ApplyTextSize(); })));
        Writing.Children.Add(Row("\uE70F", "Start new notes as", "What the pencil button makes.", Choice(["Text note", "Checklist"], _settings.StartWithChecklist ? 1 : 0, i => { _settings.StartWithChecklist = i == 1; _window.NameNewButton(); })));
        Writing.Children.Add(Row("\uE790", "Colour of new notes", "You can still change it on each note.", Choice([.. Palette.Colors.Select(c => c.Name)], Array.FindIndex(Palette.Colors, c => c.Key == _settings.NoteColour), i => _settings.NoteColour = Palette.Colors[i].Key)));
        var name = new TextBox { Text = _settings.UserName, PlaceholderText = "Your name", MaxLength = 40, Width = 200, VerticalAlignment = VerticalAlignment.Center };
        name.TextChanged += (_, _) => { if (name.Text.Trim() != _settings.UserName) { _settings.UserName = name.Text; _window.ShowGreeting(); } };
        Writing.Children.Add(Row("\uE77B", "Your name", "For the greeting above your notes.", name));

        Notes.Children.Add(Row("\uEA8F", "Show the note in reminders", "Turn this off if others can see your screen. Reminders then only say that there is one.", Switch(_settings.RemindersShowText, on => _settings.RemindersShowText = on)));
        if (!_window.RemindersAllowed) Notes.Children.Add(Row("\uE7ED", "Reminders can't be shown", "Notifications from Neatly are turned off in Windows.", Press("Turn on", MainWindow.OpenNotificationSettings)));
        Notes.Children.Add(Row("\uE74D", "Empty the trash after", "Older notes are deleted for good the next time Neatly opens or syncs." + (_window.Syncing.On ? " Your synced devices use the longest time set on any of them." : ""),
            Choice([.. Settings.TrashChoices.Select(d => $"{d} days")], Array.IndexOf(Settings.TrashChoices, _settings.TrashDays), i => { _settings.TrashDays = Settings.TrashChoices[i]; _window.ApplyTrashDays(); })));
        Notes.Children.Add(Row("\uEDE1", "Back up notes", "Save a copy you can open on this PC or on Android. Photos aren't included.", Press("Back up", _window.SaveBackup)));
        Notes.Children.Add(Row("\uE8B5", "Restore a backup", "Adds the notes in it to yours. Nothing is replaced or removed.", Press("Choose file", _window.PickBackup)));
        About.Text = $"Neatly {System.Reflection.Assembly.GetExecutingAssembly().GetName().Version?.ToString(2)} for Windows";
        _filling = false;
        ShowTiles();
    }

    internal void ScrollTo(double to) => Scroll.ChangeView(null, to, null, true);

    // ---- The colour themes -------------------------------------------------------------------

    private void ShowTiles()
    {
        if (_settings == null) return;
        _filling = true;
        Tiles.Items.Clear();
        var dark = ActualTheme == ElementTheme.Dark;
        foreach (var theme in Themes.All)
        {
            var (desk, card, strong, soft, quiet) = Themes.Sample(theme, dark);
            static Border Bar(Windows.UI.Color c, double width, double height) => new() { Background = new SolidColorBrush(c), Width = width, Height = height, CornerRadius = new(height / 2), HorizontalAlignment = HorizontalAlignment.Left };
            var small = (CornerRadius)Application.Current.Resources["ControlCornerRadius"];
            var page = new Border { Background = new SolidColorBrush(card), CornerRadius = small, Width = 52, Padding = new(8, 9, 8, 8), Child = new StackPanel { Spacing = 5, Children = { Bar(strong, 30, 5), Bar(quiet, 36, 3), Bar(quiet, 24, 3) } } };
            var picture = new Border
            {
                Background = new SolidColorBrush(desk), CornerRadius = small, Height = 62, Padding = new(8), BorderThickness = new(1), BorderBrush = Palette.Theme("CardStrokeBrush", dark),
                Child = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Center, Children = { page, new Border { Background = new SolidColorBrush(soft), CornerRadius = small, Width = 26, Height = 26, VerticalAlignment = VerticalAlignment.Bottom, Child = new FontIcon { Glyph = "\uE70F", FontSize = 11, Foreground = new SolidColorBrush(strong) } } } },
            };
            var item = new GridViewItem { Width = 116, Padding = new(6), Margin = new(0, 0, 6, 6), HorizontalContentAlignment = HorizontalAlignment.Stretch, Tag = theme,
                Content = new StackPanel { Spacing = 6, Children = { picture, new TextBlock { Text = theme.Name, Style = Look("SmallText"), HorizontalTextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.NoWrap } } } };
            AutomationProperties.SetName(item, theme.Name);
            Tiles.Items.Add(item);
            if (theme == _settings.Colours) Tiles.SelectedItem = item;
        }
        _filling = false;
    }

    internal void Pick(string key) => Tiles.SelectedItem = Tiles.Items.Cast<GridViewItem>().First(i => ((ColourTheme)i.Tag).Key == key);

    private void OnTheme(object sender, SelectionChangedEventArgs e)
    {
        if (_filling || (Tiles.SelectedItem as GridViewItem)?.Tag is not ColourTheme theme) return;
        _settings.Colours = theme;
        _ = _window.ChangeColours(Tiles.SelectedItem as FrameworkElement);
    }

    // ---- Rows --------------------------------------------------------------------------------

    private static Style Look(string key) => (Style)Application.Current.Resources[key];

    private static Grid Row(string glyph, string title, string text, FrameworkElement control)
    {
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { new TextBlock { Text = title, Style = Look("BodyText"), FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold }, new TextBlock { Text = text, Style = Look("QuietText") } } };
        Grid.SetColumn(words, 1); Grid.SetColumn(control, 2);
        AutomationProperties.SetName(control, title);
        AutomationProperties.SetHelpText(control, text);
        return new() { Style = Look("SettingRow"), ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } },
            Children = { new FontIcon { Glyph = glyph, FontSize = 20, VerticalAlignment = VerticalAlignment.Center }, words, control } };
    }

    private ComboBox Choice(string[] names, int now, Action<int> chosen)
    {
        var box = new ComboBox { Width = 200, VerticalAlignment = VerticalAlignment.Center };
        foreach (var n in names) box.Items.Add(n);
        box.SelectedIndex = now;
        box.SelectionChanged += (_, _) => { if (!_filling && box.SelectedIndex >= 0) chosen(box.SelectedIndex); };
        return box;
    }

    private ToggleSwitch Switch(bool now, Action<bool> changed)
    {
        var s = new ToggleSwitch { IsOn = now, OnContent = "", OffContent = "", MinWidth = 0, VerticalAlignment = VerticalAlignment.Center, Margin = new(0, 0, -12, 0) };
        s.Toggled += (_, _) => { if (!_filling) changed(s.IsOn); };
        return s;
    }

    private Slider Amount(int least, int most, int step, int now, Func<int, string> name, Action<int> changed)
    {
        var header = new TextBlock { Text = name(now), Style = Look("SmallText") };
        var s = new Slider { Minimum = least, Maximum = most, StepFrequency = step, SmallChange = step, LargeChange = step, Value = now, Width = 200, Header = header, IsThumbToolTipEnabled = false, VerticalAlignment = VerticalAlignment.Center };
        s.ValueChanged += (_, e) => { header.Text = name((int)e.NewValue); if (!_filling) changed((int)e.NewValue); };
        return s;
    }

    private static Button Press(string text, Func<Task> click)
    {
        var b = new Button { Content = text, Padding = new(16, 6, 16, 6), VerticalAlignment = VerticalAlignment.Center };
        b.Click += async (_, _) => await click();
        return b;
    }
}
