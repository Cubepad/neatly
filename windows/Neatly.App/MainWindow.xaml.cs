using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

public sealed partial class MainWindow : Window
{
    private readonly Dictionary<Fmt, AppBarToggleButton> _buttons = [];
    private AppBarButton _undo = null!, _redo = null!;
    private Backup? _backup;
    private Note? _note;
    private string? _password;
    private bool _loading, _dirty, _closing;

    public MainWindow()
    {
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.SetIcon("Assets/AppIcon.ico");
        BuildTools();
        Editor.Edited += () => { if (!_loading && _note != null) { _note.Content = Editor.Text; Changed(); } };
        Editor.StateChanged += UpdateTools;
        AppWindow.Closing += OnClosing;
    }

    internal NoteEditor TextEditor => Editor;
    internal ListView List => NoteList;
    internal TextBox NoteTitle => TitleBox;

    private void BuildTools()
    {
        void Add(Fmt fmt, string glyph, string name, string font = "Segoe Fluent Icons")
        {
            var b = new AppBarToggleButton { Icon = new FontIcon { Glyph = glyph, FontFamily = new(font), FontSize = 16 }, Label = name };
            ToolTipService.SetToolTip(b, name);
            b.Click += (_, _) => { Editor.Toggle(fmt); UpdateTools(); };
            _buttons[fmt] = b;
            Tools.PrimaryCommands.Add(b);
        }
        const string text = "Segoe UI Variable";
        Add(Fmt.Bold, "\uE8DD", "Bold (Ctrl+B)");
        Add(Fmt.Italic, "\uE8DB", "Italic (Ctrl+I)");
        Add(Fmt.Underline, "\uE8DC", "Underline (Ctrl+U)");
        Add(Fmt.Strike, "\uEDE0", "Strikethrough");
        Add(Fmt.Highlight, "\uE7E6", "Highlight");
        Add(Fmt.Code, "\uE943", "Code");
        Tools.PrimaryCommands.Add(new AppBarSeparator());
        Add(Fmt.Heading, "H1", "Heading", text);
        Add(Fmt.Subheading, "H2", "Subheading", text);
        Add(Fmt.Bullet, "\uE8FD", "Bullet list");
        Add(Fmt.Numbered, "1.", "Numbered list", text);
        Add(Fmt.Quote, "\u201D", "Quote", text);
        Tools.PrimaryCommands.Add(new AppBarSeparator());
        _undo = new() { Icon = new SymbolIcon(Symbol.Undo), Label = "Undo (Ctrl+Z)" };
        _redo = new() { Icon = new SymbolIcon(Symbol.Redo), Label = "Redo (Ctrl+Y)" };
        _undo.Click += (_, _) => Editor.Undo();
        _redo.Click += (_, _) => Editor.Redo();
        Tools.PrimaryCommands.Add(_undo);
        Tools.PrimaryCommands.Add(_redo);
    }

    private void UpdateTools()
    {
        var active = Editor.Active;
        foreach (var (fmt, b) in _buttons) b.IsChecked = active.Contains(fmt);
        _undo.IsEnabled = Editor.CanUndo;
        _redo.IsEnabled = Editor.CanRedo;
    }

    private void Tell(InfoBarSeverity severity, string message)
    {
        Info.Severity = severity; Info.Message = message; Info.IsOpen = true;
    }

    private void Changed()
    {
        _dirty = true;
        SaveButton.IsEnabled = true;
        AppTitleBar.Subtitle = "Editor prototype, unsaved changes";
    }

    // ---- Opening and saving ------------------------------------------------------------------

    private async void OnOpen(object sender, RoutedEventArgs e)
    {
        if (!await OkToDiscard()) return;
        var picker = new FileOpenPicker(AppWindow.Id) { FileTypeFilter = { ".json", ".neatly" } };
        if (await picker.PickSingleFileAsync() is { } file) await OpenAsync(file.Path);
    }

    public async Task OpenAsync(string path)
    {
        try
        {
            var bytes = await File.ReadAllBytesAsync(path);
            string? password = null;
            if (BackupCrypto.IsEncrypted(bytes))
            {
                password = await AskPassword("This backup is protected with a password.", "Open");
                if (password == null) return;
            }
            Show(await Task.Run(() => Backup.Load(bytes, password)));
            _password = password;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidDataException or BackupCrypto.WrongPasswordException)
        {
            Tell(InfoBarSeverity.Error, ex.Message);
        }
    }

    internal void Show(Backup backup)
    {
        _backup = backup;
        _dirty = false;
        Info.IsOpen = false;
        AppTitleBar.Subtitle = "Editor prototype";
        SaveButton.IsEnabled = true;
        NoteList.ItemsSource = null;
        NoteList.Items.Clear();
        foreach (var n in backup.Notes.Where(n => !n.IsTrashed)) NoteList.Items.Add(new ListViewItem { Tag = n, Content = Row(n) });
        if (NoteList.Items.Count > 0) NoteList.SelectedIndex = 0;
        else { _note = null; Page.Visibility = Tools.Visibility = Visibility.Collapsed; Empty.Visibility = Visibility.Visible; Tell(InfoBarSeverity.Informational, "There are no notes in this backup."); }
    }

    private static StackPanel Row(Note n)
    {
        var body = n.IsChecklist ? string.Join(", ", n.Items.Select(i => i.Text)) : RichText.Strip(n.Content.Length > 300 ? n.Content[..300] : n.Content);
        TextBlock Line(string s, string style, double opacity) => new()
        {
            Text = s.ReplaceLineEndings(" "), Style = (Microsoft.UI.Xaml.Style)Application.Current.Resources[style],
            TextTrimming = TextTrimming.CharacterEllipsis, TextWrapping = TextWrapping.NoWrap, Opacity = opacity,
        };
        return new() { Padding = new(0, 8, 0, 8), Children = { Line(n.Title.Length > 0 ? n.Title : "Untitled", "BodyStrongTextBlockStyle", 1), Line(body, "CaptionTextBlockStyle", 0.75) } };
    }

    private async void OnSave(object sender, RoutedEventArgs e) => await SaveCopy();

    private async Task<bool> SaveCopy()
    {
        if (_backup == null) return false;
        var picker = new FileSavePicker(AppWindow.Id) { SuggestedFileName = "Neatly edited" };
        void Protected() => picker.FileTypeChoices.Add("Password-protected backup", [".neatly"]);
        if (_password != null) Protected();
        picker.FileTypeChoices.Add("Unencrypted backup", [".json"]);
        if (_password == null) Protected();
        if (await picker.PickSaveFileAsync() is not { } file) return false;
        try
        {
            string? password = null;
            if (Path.GetExtension(file.Path).Equals(".neatly", StringComparison.OrdinalIgnoreCase))
                password = _password ?? await AskPassword("Choose a password for this backup. If you forget it, the backup can't be opened.", "Save", 8);
            else password = "";
            if (password == null) return false;
            var backup = _backup;
            await Task.Run(() => Write(backup, file.Path, password));
            _dirty = false;
            AppTitleBar.Subtitle = "Editor prototype";
            Tell(InfoBarSeverity.Success, $"Saved to {file.Path}");
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { Tell(InfoBarSeverity.Error, ex.Message); return false; }
    }

    /// <summary>Writes beside the target first, so a failure can't leave a half-written backup.</summary>
    internal static void Write(Backup backup, string path, string password)
    {
        var temp = path + ".tmp";
        File.WriteAllBytes(temp, backup.Save(password));
        File.Move(temp, path, overwrite: true);
    }

    private async Task<string?> AskPassword(string message, string button, int minLength = 1)
    {
        var box = new PasswordBox { Header = message };
        var dialog = new ContentDialog { XamlRoot = Root.XamlRoot, Title = "Backup password", Content = box, PrimaryButtonText = button, CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary, IsPrimaryButtonEnabled = false };
        box.PasswordChanged += (_, _) => dialog.IsPrimaryButtonEnabled = box.Password.Length >= minLength;
        if (minLength > 1) box.PlaceholderText = $"At least {minLength} characters";
        return await dialog.ShowAsync() == ContentDialogResult.Primary ? box.Password : null;
    }

    private async Task<bool> OkToDiscard()
    {
        if (!_dirty) return true;
        var dialog = new ContentDialog { XamlRoot = Root.XamlRoot, Title = "Save your changes?", Content = "Your edits haven't been saved to a file yet.", PrimaryButtonText = "Save a copy", SecondaryButtonText = "Don't save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary };
        return await dialog.ShowAsync() switch
        {
            ContentDialogResult.Primary => await SaveCopy(),
            ContentDialogResult.Secondary => true,
            _ => false,
        };
    }

    private async void OnClosing(Microsoft.UI.Windowing.AppWindow sender, Microsoft.UI.Windowing.AppWindowClosingEventArgs e)
    {
        if (!_dirty || _closing) return;
        e.Cancel = true;
        if (await OkToDiscard()) { _closing = true; Close(); }
    }

    // ---- The open note -----------------------------------------------------------------------

    private void OnNoteSelected(object sender, SelectionChangedEventArgs e)
    {
        // Refresh the row we're leaving, so the list shows its edits.
        if (e.RemovedItems.OfType<ListViewItem>().FirstOrDefault() is { Tag: Note left } row) row.Content = Row(left);
        if ((NoteList.SelectedItem as ListViewItem)?.Tag is not Note note) return;
        _loading = true;
        _note = note;
        Empty.Visibility = Visibility.Collapsed;
        Page.Visibility = Visibility.Visible;
        TitleBox.Text = note.Title;
        var text = !note.IsChecklist;
        Tools.Visibility = Editor.Visibility = text ? Visibility.Visible : Visibility.Collapsed;
        ChecklistScroll.Visibility = text ? Visibility.Collapsed : Visibility.Visible;
        Info.IsOpen = false;
        if (!text) BuildChecklist(note);
        else if (!Editor.Load(note.Content)) Tell(InfoBarSeverity.Warning, "This note has characters this editor can't show exactly, so it's read-only here.");
        _loading = false;
    }

    private void OnTitleChanged(object sender, TextChangedEventArgs e)
    {
        // Compare first: TextBox raises this after loading a note too.
        if (_loading || _note == null || _note.Title == TitleBox.Text) return;
        _note.Title = TitleBox.Text;
        Changed();
    }

    private void BuildChecklist(Note note, string? focus = null)
    {
        Checklist.Children.Clear();
        var items = note.Items;
        for (var n = 0; n < items.Count; n++)
        {
            var (item, index) = (items[n], n);
            var check = new CheckBox { IsChecked = item.Checked, MinWidth = 0, Margin = new(item.Indent * 28, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
            var box = new TextBox { Text = item.Text, PlaceholderText = "List item", BorderThickness = new(0), Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent), VerticalAlignment = VerticalAlignment.Center };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(box, "List item");
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(check, item.Text.Length > 0 ? item.Text : "List item");
            check.Click += (_, _) => { item.Checked = check.IsChecked == true; Changed(); };
            box.TextChanged += (_, _) => { if (item.Text != box.Text) { item.Text = box.Text; Changed(); } };
            box.PreviewKeyDown += (_, e) =>
            {
                if (e.Key == VirtualKey.Enter)
                {
                    e.Handled = true;
                    var added = note.InsertItem(index + 1, item.Indent);
                    Changed(); BuildChecklist(note, added.Id);
                }
                else if (e.Key == VirtualKey.Back && box.Text.Length == 0 && items.Count > 1)
                {
                    e.Handled = true;
                    note.RemoveItem(item);
                    Changed(); BuildChecklist(note, items[index > 0 ? index - 1 : 1].Id);
                }
            };
            var row = new Grid { ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } } };
            Grid.SetColumn(box, 1);
            row.Children.Add(check); row.Children.Add(box);
            Checklist.Children.Add(row);
            if (item.Id == focus) box.Loaded += (_, _) => { box.Focus(FocusState.Programmatic); box.SelectionStart = box.Text.Length; };
        }
    }
}
