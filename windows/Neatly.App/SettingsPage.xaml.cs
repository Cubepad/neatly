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
        foreach (var p in (StackPanel[])[Colours, Layout, Writing, Notes, Backups]) p.Children.Clear();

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
        Writing.Children.Add(Row("\uE765", "Quick note from any app", _window.QuickKeyWorks ? "This shortcut opens a small note on top of whatever you're doing, while Neatly is open." : "Another app is using this shortcut. Choose a different one.",
            Choice([.. QuickKey.Choices.Select(c => c.Name), "Off"], _settings.QuickKey ?? QuickKey.Choices.Length, i => { _settings.QuickKey = i < QuickKey.Choices.Length ? i : null; _window.UseQuickKey(); Update(); })));
        Writing.Children.Add(Row("\uE71B", "Link previews", "Shows a card for each page a note links to. To do that, Neatly opens the page, so its website can tell that someone did.", Switch(_settings.LinkPreviews, on => { _settings.LinkPreviews = on; _window.PreviewsChanged(); })));
        var name = new TextBox { Text = _settings.UserName, PlaceholderText = "Your name", MaxLength = 40, Width = 200, VerticalAlignment = VerticalAlignment.Center };
        name.TextChanged += (_, _) => { if (name.Text.Trim() != _settings.UserName) { _settings.UserName = name.Text; _window.ShowGreeting(); } };
        Writing.Children.Add(Row("\uE77B", "Your name", "For the greeting above your notes.", name));

        Notes.Children.Add(Row("\uEA8F", "Show the note in reminders", "Turn this off if others can see your screen. Reminders then only say that there is one.", Switch(_settings.RemindersShowText, on => _settings.RemindersShowText = on)));
        if (!_window.RemindersAllowed) Notes.Children.Add(Row("\uE7ED", "Reminders can't be shown", "Notifications from Neatly are turned off in Windows.", Press("Turn on", MainWindow.OpenNotificationSettings)));
        Notes.Children.Add(Row("\uE74D", "Empty the trash after", "Older notes are deleted for good the next time Neatly opens or syncs." + (_window.Syncing.On ? " Your synced devices use the longest time set on any of them." : ""),
            Choice([.. Settings.TrashChoices.Select(d => $"{d} days")], Array.IndexOf(Settings.TrashChoices, _settings.TrashDays), i => { _settings.TrashDays = Settings.TrashChoices[i]; _window.ApplyTrashDays(); })));
        AddBackupRows();
        About.Text = $"Neatly {System.Reflection.Assembly.GetExecutingAssembly().GetName().Version?.ToString(2)} for Windows";
        _filling = false;
        ShowTiles();
        ShowMine();
    }

    private void AddBackupRows()
    {
        var every = _settings.BackupEvery;
        Backups.Children.Add(Row("\uE823", "Automatic backups", $"While Neatly is open, it saves a copy locked with a password and keeps the newest {Neatly.Core.BackupFolder.Keep}. Photos and locked notes aren't included.",
            Choice(["Off", "Every day", "Every week"], Array.IndexOf(Settings.BackupChoices, every), async i => { await _window.SetBackups(Settings.BackupChoices[i]); Update(); })));
        if (every > 0)
        {
            Backups.Children.Add(Row("\uE8B7", "Backup folder", _settings.BackupTo ?? "", Press("Change", async () => { if (await _window.PickBackupFolder()) await _window.BackUpNow(asked: true); })));
            Backups.Children.Add(Row("\uE8D7", "Backup password", "Changing it only affects backups made from now on.", Press("Change", async () => { if (await _window.PickBackupPassword()) _window.Say("Backup password changed"); })));
            var last = _settings.BackedUpAt is { } at ? $"{at.LocalDateTime:d MMMM}, {at.LocalDateTime:t}" : "Not yet";
            Backups.Children.Add(Row("\uE777", "Last automatic backup", _settings.BackupProblem is { } problem ? $"{last}. The latest try didn't work: {problem}." : last, Press("Back up now", () => _window.BackUpNow(asked: true))));
        }
        Backups.Children.Add(Row("\uEDE1", "Save a backup", "A copy you can open on this PC or on Android. Photos and locked notes aren't included.", Press("Choose where", _window.SaveBackup)));
        Backups.Children.Add(Row("\uE8B5", "Restore a backup", "Adds the notes in it to yours. Nothing is replaced or removed.", Press("Choose file", _window.PickBackup)));
    }

    internal void ScrollTo(double to) => Scroll.ChangeView(null, to, null, true);

    // ---- The colour themes -------------------------------------------------------------------

    private void ShowTiles()
    {
        if (_settings == null) return;
        _filling = true;
        Tiles.Items.Clear();
        var dark = ActualTheme == ElementTheme.Dark;
        foreach (var theme in Themes.With(_settings.MyThemes))
        {
            var item = new GridViewItem { Width = 116, Padding = new(6), Margin = new(0, 0, 6, 6), HorizontalContentAlignment = HorizontalAlignment.Stretch, Tag = theme,
                Content = new StackPanel { Spacing = 6, Children = { ThemeForm.Picture(theme, dark), new TextBlock { Text = theme.Name, Style = Look("SmallText"), HorizontalTextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.NoWrap } } } };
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
        ShowMine();
        _ = _window.ChangeColours(Tiles.SelectedItem as FrameworkElement);
    }

    /// <summary>The theme in use can be changed if it's one of yours.</summary>
    private void ShowMine() => EditTheme.Visibility = _settings.MyThemes.Any(t => t.Key == _settings.Colours.Key) ? Visibility.Visible : Visibility.Collapsed;
    private void OnNewTheme(object sender, RoutedEventArgs e) => _ = MakeTheme(null);
    private void OnEditTheme(object sender, RoutedEventArgs e) => _ = MakeTheme(_settings.Colours);

    private async Task MakeTheme(ColourTheme? from)
    {
        var form = new ThemeForm(from);
        var dialog = new ContentDialog { Title = from == null ? "Make a theme" : "Edit theme", Content = form, PrimaryButtonText = from == null ? "Save and use" : "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary };
        if (from != null) dialog.SecondaryButtonText = "Delete";
        var answer = await _window.Show(dialog);
        if (answer == ContentDialogResult.Primary) KeepTheme(form.Theme);
        else if (answer == ContentDialogResult.Secondary) DropTheme(from!);
    }

    internal void KeepTheme(ColourTheme theme)
    {
        var mine = _settings.MyThemes.ToList();
        if (mine.FindIndex(t => t.Key == theme.Key) is >= 0 and var at) mine[at] = theme; else mine.Add(theme);
        (_settings.MyThemes, _settings.Colours) = (mine, theme);
        Recolour();
    }

    internal void DropTheme(ColourTheme theme)
    {
        var was = _settings.MyThemes;
        (_settings.MyThemes, _settings.Colours) = ([.. was.Where(t => t.Key != theme.Key)], Themes.All[0]);
        Recolour();
        _window.Say($"\u201C{theme.Name}\u201D deleted", () => { _settings.MyThemes = was; _settings.Colours = theme; Recolour(); });
    }

    private void Recolour() { ShowTiles(); ShowMine(); _ = _window.ChangeColours(Tiles); }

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
