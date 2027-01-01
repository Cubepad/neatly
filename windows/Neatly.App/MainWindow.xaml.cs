using System.Collections.ObjectModel;
using System.Security.Cryptography;
using Microsoft.Data.Sqlite;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.System;
using Windows.UI.Core;

namespace NeatlyApp;

/// <summary>
/// The window: sections and labels on the left, then the list, then the open note (MainWindow.Note.cs).
/// </summary>
public sealed partial class MainWindow : Window
{
    private enum Section { Notes, Reminders, Archive, Trash, Label, Locked }
    private enum Sort { Edited, Created, Title }

    private readonly NoteStore? _store;
    private readonly Preferences _prefs;
    private readonly Settings _settings;
    private readonly Dictionary<Note, NoteRow> _rows = [];
    private List<NoteRow> _shown = [];
    private readonly RowGroup _pinned = new("Pinned"), _others = new("Everything else");
    private ObservableCollection<object> _cards = []; // What the list holds: the start of _all, and more of it as you scroll.
    private List<object> _all = [];
    private int _room = Batch;
    private const int Batch = 24;
    private readonly NavigationViewItem _notesItem = Item("Notes", "\uE70B"), _remindersItem = Item("Reminders", "\uEA8F"), _archiveItem = Item("Archive", "\uE7B8"), _trashItem = Item("Trash", "\uE74D"), _newLabelItem = Item("New label", "\uE710");
    private readonly DispatcherTimer _toastTimer = new() { Interval = TimeSpan.FromSeconds(8) };
    private Section _section;
    private string? _label;
    private bool _refreshing;
    private Action? _undoAction;
    private readonly SyncRunner _sync = null!;
    private UIElement? _page; // Sync or Settings, when one of them is shown instead of the notes.

    private NoteStore Store => _store!;
    private bool Dark => Root.ActualTheme == ElementTheme.Dark;
    private Sort SortBy => (Sort)Math.Clamp(_prefs["sort"], 0, 2);

    internal NoteEditor TextEditor => Editor;
    internal ListView List => NoteList;
    internal TextBox NoteTitle => TitleBox;
    internal AutoSuggestBox SearchBox => Search;
    internal NoteStore? Notes => _store;
    internal SyncRunner Syncing => _sync;
    internal SyncPage SyncView => Sync;
    internal StackPanel Photos => PhotoStrip;
    internal IReadOnlyList<object> Cards => _all;
    internal StackPanel Coming => ComingUpCards;
    internal string ReminderText => ReminderChip.Visibility == Visibility.Visible ? ReminderChipText.Text : "";
    internal void GoHome() { Go(Section.Notes); BuildNav(); }
    internal void GoToReminders() { Go(Section.Reminders); BuildNav(); }
    internal string Said => Toast.Message;
    internal string Heading => SectionTitle.Text;

    public MainWindow(string folder)
    {
        _prefs = new(folder);
        _settings = new(_prefs);
        Themes.Apply(_settings.Colours, _settings.PureBlack); // First, so everything below starts in the right colours.
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.SetIcon("Assets/AppIcon.ico");
        PlaceWindow();
        ApplyColours();
        BuildTools();
        ToolRow.SizeChanged += OnToolsFirstShown;
        try
        {
            _store = Reminding.OpenStore(folder);
            _store.TrashDays = _settings.TrashDays;
            _sync = new(this, _store, _prefs);
            if (!_sync.On) _store.PurgeTrash(); // Otherwise sync does it, because another device may keep them longer.
        }
        catch (Exception e) when (IsStorageError(e))
        {
            _store?.Dispose();
            _store = null;
            Nav.Visibility = Search.Visibility = Visibility.Collapsed;
            AppTitleBar.IsPaneToggleButtonVisible = false;
            Problem.Visibility = Visibility.Visible;
            ProblemText.Text = e.Message;
            return;
        }

        Editor.Edited += () => { if (!_loading && _note != null) { _note.Content = Editor.Text; Changed(); } };
        Editor.StateChanged += UpdateTools;
        Editor.PicturePasted += OnPhotoPasted;
        StartLinks();
        Editor.FindAsked += OnFindKey;
        Editor.Edited += ShowFound;
        Sync.Attach(this, _sync);
        Options.Attach(this, _settings);
        _sync.StateChanged += ShowSyncProblem;
        _saveTimer.Tick += (_, _) => SaveNow();
        _toastTimer.Tick += (_, _) => HideToast();
        (Toast.Shadow, Toast.Translation, Toast.Visibility) = (new ThemeShadow(), new(0, 0, 32), Visibility.Collapsed); // Or its shadow would show without it.
        Toast.RegisterPropertyChangedCallback(InfoBar.IsOpenProperty, (_, _) => Toast.Visibility = Toast.IsOpen ? Visibility.Visible : Visibility.Collapsed);
        Info.RegisterPropertyChangedCallback(InfoBar.IsOpenProperty, (_, _) => Info.Visibility = Info.IsOpen ? Visibility.Visible : Visibility.Collapsed);
        Toast.Closed += (_, _) => _toastTimer.Stop();
        ApplyTrashDays();
        ApplyTextSize();
        NameNewButton();
        UseList();
        foreach (var (sort, text) in (ReadOnlySpan<(Sort, string)>)[(Sort.Edited, "Last edited"), (Sort.Created, "Date created"), (Sort.Title, "Title A\u2013Z")])
        {
            var choice = new RadioMenuFlyoutItem { Text = text, GroupName = "sort", IsChecked = SortBy == sort };
            choice.Click += (_, _) => { _prefs["sort"] = (int)sort; _prefs.Save(); Refresh(afresh: true); };
            SortMenu.Items.Add(choice);
        }
        Shortcut(VirtualKey.N, VirtualKeyModifiers.Control, () => New(false));
        Shortcut(VirtualKey.N, VirtualKeyModifiers.Control | VirtualKeyModifiers.Shift, () => New(true));
        Shortcut(VirtualKey.F, VirtualKeyModifiers.Control, () => OnFindKey(false));
        Shortcut(VirtualKey.H, VirtualKeyModifiers.Control, () => OnFindKey(true));
        Shortcut(VirtualKey.F1, VirtualKeyModifiers.None, ShowHelp);
        Shortcut(VirtualKey.F9, VirtualKeyModifiers.None, () => PutBeside(!_settings.NoteBeside));
        Shortcut(VirtualKey.Left, VirtualKeyModifiers.Menu, Back);
        Shortcut(VirtualKey.Right, VirtualKeyModifiers.Menu, Forward);
        Shortcut(VirtualKey.GoBack, VirtualKeyModifiers.None, Back);
        Shortcut(VirtualKey.GoForward, VirtualKeyModifiers.None, Forward);
        Root.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler(OnMouseArrows), true);
        Root.PreviewKeyDown += (_, k) => { if (k.Key == VirtualKey.Escape && (_drag != null || Picking)) { k.Handled = true; if (_drag != null) Cancel(); else StopPicking(); } };
        Root.ActualThemeChanged += (_, _) => { BuildNav(); Refresh(); Tint(); if (_note != null) ShowState(); };
        Activated += (_, e) => { if (e.WindowActivationState == WindowActivationState.Deactivated) SaveNow(); else { Refresh(); if (_page == Sync) Sync.Update(); if (_sync.On && DateTimeOffset.Now - (_sync.LastAt ?? default) > TimeSpan.FromSeconds(30)) _ = _sync.Run(); } };
        AppWindow.Closing += OnClosing;
        Body.SizeChanged += (_, _) => LayOut();
        NoteList.Loaded += OnListLoaded;
        NoteList.Loaded += (_, _) => LayOut();
        NoteList.Loaded += DealCards;
        void WindowsChanged() => DispatcherQueue.TryEnqueue(() => { if (_settings.Colours.Key == "Windows") ApplyColours(); });
        Themes.WindowsColoursChanged += WindowsChanged;
        Closed += (_, _) => Themes.WindowsColoursChanged -= WindowsChanged;
        Tint();
        BuildNav();
        Refresh(afresh: true);
        OpenFirst();
        if (Store.Unreadable > 0) Tell(InfoBarSeverity.Warning, $"{Store.Unreadable} of your notes or labels are damaged and can't be shown. They haven't been changed.");
        try { Store.CleanUpPhotos(); } catch (Exception e) when (IsStorageError(e)) { /* Next time. */ }
        StartReminders(folder);
        StartBackups();
        StartLocked();
        var pages = Store.Previews(Task.FromResult);
        _ = Task.Run(() => { using (pages) pages.CleanUp(); });
        _ = _sync.Run();
    }

    private void Shortcut(VirtualKey key, VirtualKeyModifiers modifiers, Action action)
    {
        var a = new KeyboardAccelerator { Key = key, Modifiers = modifiers };
        a.Invoked += (_, e) => { e.Handled = true; if (Pad == null) action(); };
        Root.KeyboardAccelerators.Add(a);
        Root.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
    }

    // ---- The window itself -------------------------------------------------------------------

    private void PlaceWindow()
    {
        var scale = GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(this)) / 96.0;
        if (AppWindow.Presenter is OverlappedPresenter p) (p.PreferredMinimumWidth, p.PreferredMinimumHeight) = ((int)(860 * scale), (int)(500 * scale));
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        int Fit(string key, int normal, int max) => Math.Min(max, _prefs[key] is > 0 and var saved ? saved : (int)(normal * scale));
        AppWindow.Resize(new(Fit("width", 1240, area.Width), Fit("height", 800, area.Height)));
        if (_prefs["maximized"] == 1) (AppWindow.Presenter as OverlappedPresenter)?.Maximize();
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint window);
    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern int SetForegroundWindow(nint window);

    public void ComeForward()
    {
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } p) p.Restore();
        Activate();
        _ = SetForegroundWindow(WinRT.Interop.WindowNative.GetWindowHandle(this));
    }

    private async void OnClosing(AppWindow sender, AppWindowClosingEventArgs e)
    {
        if (!ShutSmalls() || !Leave())
        {
            e.Cancel = true;
            if (await Ask("Close without saving?", "Your last changes couldn't be saved.", "Close anyway", ContentDialogButton.Close)) { _note = null; foreach (var s in _smalls.ToList()) s.LetGo(); RequestClose(); }
            return;
        }
        Finish();
    }

    /// <summary>Closes the window from code, which doesn't raise the Closing event.</summary>
    internal void RequestClose()
    {
        if (ShutSmalls() && Leave()) { Finish(); Close(); }
    }

    private void Finish()
    {
        if (AppWindow.Presenter is OverlappedPresenter p)
        {
            _prefs["maximized"] = p.State == OverlappedPresenterState.Maximized ? 1 : 0;
            if (p.State == OverlappedPresenterState.Restored) (_prefs["width"], _prefs["height"]) = (AppWindow.Size.Width, AppWindow.Size.Height);
        }
        _prefs.Save();
        AppWindow.Hide(); // Sync can take a moment to write the last changes.
        _sync.Close();
        StopReminders();
        _backupTimer.Stop();
        _lockTimer.Stop();
        PcLock.Stop(Handle);
        QuickKey.Set(WinRT.Interop.WindowNative.GetWindowHandle(this), null, () => { });
        _previews?.Dispose();
        Store.Dispose();
    }

    private void OnPaneToggle(TitleBar sender, object args) => Nav.IsPaneOpen = !Nav.IsPaneOpen;

    // ---- Telling and asking ------------------------------------------------------------------

    internal static bool IsStorageError(Exception e) => e is StoreException or SqliteException or IOException or UnauthorizedAccessException or CryptographicException;

    /// <summary>Does something with the notes file. If that fails, says so and returns false.</summary>
    private bool Try(Action action)
    {
        try { action(); return true; }
        catch (Exception e) when (IsStorageError(e))
        {
            Tell(InfoBarSeverity.Error, "Couldn't save to this PC. " + (e is SqliteException { SqliteErrorCode: 13 } ? "The disk is full." : e.Message));
            return false;
        }
    }

    private void Tell(InfoBarSeverity severity, string message)
    {
        Info.Severity = severity; Info.Message = message; Info.IsOpen = true;
    }

    internal void Say(string message, Action? undo = null, string button = "Undo")
    {
        _undoAction = undo;
        Toast.Message = message;
        if (undo != null)
        {
            var b = new Button { Content = button };
            b.Click += (_, _) => { HideToast(); undo(); };
            Toast.ActionButton = b;
        }
        else Toast.ActionButton = null;
        Toast.IsOpen = true;
        _toasts++;
        Motion.Enter(Toast, 28);
        _toastTimer.Stop(); _toastTimer.Start();
    }

    private int _toasts;
    private void HideToast()
    {
        _toastTimer.Stop();
        var mine = _toasts;
        Motion.FadeOut(Toast, () => { if (mine == _toasts) Toast.IsOpen = false; }); // Unless something else was said meanwhile.
    }

    internal void UndoLast() { HideToast(); _undoAction?.Invoke(); }

    internal async Task<bool> Ask(string title, string text, string yes, ContentDialogButton normal = ContentDialogButton.Primary) =>
        await Show(new() { Title = title, Content = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap }, PrimaryButtonText = yes, CloseButtonText = "Cancel", DefaultButton = normal }) == ContentDialogResult.Primary;

    private bool _dialogOpen;
    internal async Task<ContentDialogResult> Show(ContentDialog dialog)
    {
        if (_dialogOpen) return ContentDialogResult.None; // Windows allows one at a time.
        _dialogOpen = true;
        if (!Root.IsLoaded) // Started with a file to open: there's nothing to show a dialog on yet.
        {
            var loaded = new TaskCompletionSource();
            Root.Loaded += (_, _) => loaded.TrySetResult();
            await loaded.Task;
        }
        dialog.XamlRoot = Root.XamlRoot;
        dialog.RequestedTheme = Root.ActualTheme;
        try { return await dialog.ShowAsync(); }
        finally { _dialogOpen = false; }
    }

    // ---- Sections and labels -----------------------------------------------------------------

    private static NavigationViewItem Item(string text, string glyph) => new() { Content = text, Icon = new FontIcon { Glyph = glyph } };

    internal void BuildNav()
    {
        _refreshing = true;
        Nav.MenuItems.Clear();
        _newLabelItem.SelectsOnInvoked = false;
        foreach (var i in (object[])[_notesItem, _remindersItem, _lockedItem, _archiveItem, _trashItem, new NavigationViewItemSeparator()]) Nav.MenuItems.Add(i);
        foreach (var label in Store.Labels)
        {
            var item = new NavigationViewItem { Content = label.Name, Icon = LabelLook.Icon(label.Icon, label.Color, Dark) };
            item.Tag = label;
            var edit = new MenuFlyoutItem { Text = "Edit label", Icon = new FontIcon { Glyph = "\uE70F" } };
            var delete = new MenuFlyoutItem { Text = "Delete label", Icon = new FontIcon { Glyph = "\uE74D" } };
            edit.Click += async (_, _) => await EditLabel(label);
            delete.Click += async (_, _) => await DeleteLabel(label);
            item.ContextFlyout = new MenuFlyout { Items = { edit, delete } };
            Nav.MenuItems.Add(item);
        }
        Nav.MenuItems.Add(_newLabelItem);
        Nav.SelectedItem = _page == Sync ? SyncItem : _page == Options ? Nav.SettingsItem : _page == Guide ? HelpItem : _section switch
        {
            Section.Reminders => _remindersItem,
            Section.Locked => _lockedItem,
            Section.Archive => _archiveItem,
            Section.Trash => _trashItem,
            Section.Label => Nav.MenuItems.OfType<NavigationViewItem>().FirstOrDefault(i => (i.Tag as Label)?.Id == _label) ?? _notesItem,
            _ => _notesItem,
        };
        _refreshing = false;
    }

    private void OnNavigated(NavigationView sender, NavigationViewSelectionChangedEventArgs e)
    {
        if (_refreshing || e.SelectedItem is not NavigationViewItem item) return;
        ShowPage(e.IsSettingsSelected ? Options : item == SyncItem ? Sync : item == HelpItem ? Guide : null);
        if (_page != null) return;
        var (section, label) = item == _remindersItem ? (Section.Reminders, null) : item == _lockedItem ? (Section.Locked, null) : item == _archiveItem ? (Section.Archive, null) : item == _trashItem ? (Section.Trash, null)
            : item.Tag is Label l ? (Section.Label, l.Id) : (Section.Notes, (string?)null);
        Go(section, label);
        OpenFirst();
        if (section == Section.Locked && Store is { IsVaultOpen: false, LockedCount: > 0 }) OnOpenLocked(this, new());
    }

    internal void ShowSync(bool on) => ShowPage(on ? Sync : null);
    internal void ShowHelp() { ShowPage(Guide); BuildNav(); }
    internal void ShowSettings(bool on) { ShowPage(on ? Options : null); BuildNav(); }

    internal void ScrollSettings(double to) { Options.UpdateLayout(); Options.ScrollTo(to); }

    private void ShowPage(UIElement? page)
    {
        var changed = _page != page;
        _page = page;
        if (page != null) { SaveNow(); StopPicking(); }
        if (page == Sync) Sync.Update(); else if (page == Options) Options.Update();
        foreach (var e in (UIElement[])[Sync, Options, Guide, NotesView]) e.Visibility = e == (page ?? NotesView) ? Visibility.Visible : Visibility.Collapsed;
        if (changed) { Motion.Enter(page ?? NotesView, 18); Went(); }
    }

    /// <summary>Marks Sync in the menu when it has stopped, wherever you are in the app.</summary>
    private void ShowSyncProblem()
    {
        if (_sync.Problem != null && SyncItem.InfoBadge == null) SyncItem.InfoBadge = new InfoBadge { Style = (Style)Application.Current.Resources["CriticalIconInfoBadgeStyle"] };
        else if (_sync.Problem == null) SyncItem.InfoBadge = null;
        AutomationProperties.SetName(SyncItem, _sync.Problem != null ? "Sync, stopped" : "Sync");
    }

    private void Go(Section section, string? label = null)
    {
        if (_page != null) { ShowPage(null); BuildNav(); }
        StopPicking();
        var moved = (_section, _label) != (section, label);
        Glide(() =>
        {
            (_section, _label) = (section, label);
            StopSearching();
            Refresh(afresh: true);
        });
        if (moved) Motion.Enter(SectionTitle, 8);
    }

    private async void OnNavInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs e)
    {
        if (e.InvokedItemContainer == _newLabelItem) await EditLabel(null);
        else if (_page == null && ReferenceEquals(e.InvokedItemContainer, Nav.SelectedItem)) ShowListAgain();
    }

    /// <summary>What's chosen in the menu was clicked again, which is for getting back to the list itself.</summary>
    private void ShowListAgain()
    {
        if (Searching) { Go(_section, _label); OpenFirst(); }
        else if (Reading) CloseNote();
        else { StopPicking(); _scroller?.ChangeView(null, 0, null); }
    }

    // ---- The list ----------------------------------------------------------------------------

    private bool InSection(Note n) => Store.IsLocked(n) == (_section == Section.Locked) && _section switch
    {
        Section.Locked => true,
        Section.Notes => !n.IsTrashed && !n.IsArchived,
        Section.Reminders => n.ReminderAt != null && !n.IsTrashed,
        Section.Archive => n.IsArchived && !n.IsTrashed,
        Section.Trash => n.IsTrashed,
        _ => !n.IsTrashed && n.LabelIds.Contains(_label!),
    };

    private (Section, string?, string, string, NoteType) _looked;
    /// <summary>The notes to show, in order. The same rules as NeatlyViewModel.home on Android.</summary>
    private List<Note> Wanted()
    {
        // The open note stays while you change it, even if it no longer fits, but not when you look for something else.
        var looking = (_section, _label, Search.Text.Trim(), FilterText, Type);
        var place = looking == _looked ? _shown.FindIndex(r => r.Note == _note) : -1;
        _looked = looking;
        if (Searching)
        {
            var results = Store.Find(Search.Text, Filters);
            if (place >= 0 && Belongs(_note!) && !results.Contains(_note!)) results.Insert(Math.Min(place, results.Count), _note!);
            return results;
        }
        var found = (_section == Section.Locked ? Store.LockedNotes : Store.Notes).Where(n => InSection(n) && !(n.IsBlank && IsOut(n)) && (SearchFilters.IsType(n, Type) || place >= 0 && n == _note));
        IEnumerable<Note> sorted = _section == Section.Trash ? found.OrderByDescending(n => n.TrashedAt)
            : _section == Section.Reminders ? found.OrderBy(n => n.ReminderAt)
            : SortBy == Sort.Edited ? found.OrderByDescending(n => n.UpdatedAt)
            : SortBy == Sort.Created ? found.OrderByDescending(n => n.CreatedAt)
            : found.OrderBy(n => string.IsNullOrWhiteSpace(n.Title) ? n.Content : n.Title, StringComparer.CurrentCultureIgnoreCase);
        return _section is Section.Notes or Section.Label ? [.. sorted.OrderByDescending(n => n.IsPinned).ThenByDescending(n => n.IsPinned ? n.PinOrder : 0)] : [.. sorted];
    }

    /// <summary>Brings the list up to date, moving only what changed unless <paramref name="afresh"/>.</summary>
    private void Refresh(bool afresh = false)
    {
        if (_store == null) return;
        foreach (var s in _smalls.ToList()) s.Look();
        Went();
        var wanted = Wanted().Select(n => _rows.TryGetValue(n, out var row) ? row : _rows[n] = new(n, async name => await Decode(name, width: _photoWidth), name => Store.Photos.Ratio(name), PageFor)).ToList();
        foreach (var gone in _rows.Keys.Where(n => !Store.Has(n)).ToList()) _rows.Remove(gone);
        if (Picking && _picks.RemoveWhere(n => !wanted.Any(r => r.Note == n)) > 0) { Later(ShowPicks); }
        void Fill()
        {
            _refreshing = true;
            afresh |= NoteList.ItemsSource == null;
            var pinned = !Searching && _section is Section.Notes or Section.Label ? wanted.TakeWhile(r => r.Note.IsPinned).Count() : 0;
            (_pinned.Count, _others.Count) = (pinned, wanted.Count - pinned);
            _all = _section == Section.Reminders && !Searching ? ByDay(wanted) : pinned == 0 ? [.. wanted] : pinned == wanted.Count ? [_pinned, .. wanted] : [_pinned, .. wanted[..pinned], _others, .. wanted[pinned..]];
            _shown = wanted;
            if (afresh) (_cards, _room) = ([], Batch);
            if (_note != null && _all.FindIndex(c => c is NoteRow r && r.Note == _note) is var place && place < 400) _room = Math.Max(_room, place + 6); // Further down than that, finding it isn't worth the wait.
            Hold();
            if (afresh) NoteList.ItemsSource = _cards;
            if (NoteList.SelectionMode == ListViewSelectionMode.Single) NoteList.SelectedItem = _note != null && _rows.TryGetValue(_note, out var open) && _cards.Contains(open) ? open : null;
            _refreshing = false;
        }
        if (afresh || !wanted.SequenceEqual(_shown)) Glide(Fill); else Fill();

        ShowFilters();
        SectionTitle.Text = Searching ? "Search" : _section switch { Section.Reminders => "Reminders", Section.Locked => "Locked", Section.Archive => "Archive", Section.Trash => "Trash", Section.Label => Store.LabelById(_label!)?.Name ?? "", _ => "" };
        ShowGreeting();
        ShowComingUp();
        SectionNote.Text = Searching ? wanted.Count == 1 ? "1 result" : $"{wanted.Count} results" : _section == Section.Notes ? $"{DateTime.Now:dddd}, {DateTime.Now:M}" : wanted.Count == 1 ? "1 note" : $"{wanted.Count} notes";
        if (Picking) (SectionTitle.Text, SectionNote.Text) = ($"{_picks.Count} selected", "Click notes to add or remove them");
        TrashBanner.Visibility = _section == Section.Trash && !Searching && !Picking && wanted.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        SortButton.Visibility = Searching || _section is Section.Trash or Section.Reminders ? Visibility.Collapsed : Visibility.Visible;
        var wasEmpty = ListEmpty.Visibility == Visibility.Visible;
        ListEmpty.Visibility = wanted.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (wanted.Count == 0 && !wasEmpty) Motion.Enter(ListEmpty, 16);
        (EmptyTitle.Text, EmptyText.Text) = Store.Notes.Count == 0 ? ("Write your first note", "It saves itself as you type.") : ("Nothing open", "Pick a note from the list, or start a new one.");
        ListEmptyIcon.Glyph = Searching ? "\uE721" : _section switch { Section.Reminders => "\uEA8F", Section.Archive => "\uE7B8", Section.Trash => "\uE74D", Section.Label => "\uE8EC", _ => "\uE70F" };
        (ListEmptyTitle.Text, ListEmptyText.Text) =
            Searching ? ("Nothing matches", Filters.IsActive ? "Try another word, or loosen the filters." : $"No notes contain \u201C{Search.Text.Trim()}\u201D. Try a different word.")
            : Type == NoteType.Lists ? ("No lists yet", "Press Ctrl+Shift+N to start a checklist.")
            : Type == NoteType.Photos ? ("No photos yet", "Drop a picture on an open note, or paste one into it.")
            : _section switch
            {
                Section.Reminders => ("No reminders", "Open a note and use the bell to be reminded of it."),
                Section.Archive => ("Archive is empty", "Archive a note to keep it out of the way without deleting it."),
                Section.Trash => ("Trash is empty", $"Deleted notes wait here for {Store.TrashDays} days before they're gone."),
                Section.Label => ("No notes here yet", "New notes you make here get this label automatically."),
                _ => ("A clean slate", "Press Ctrl+N to jot something down, or restore a backup in Settings."),
            };
        ShowLocked(wanted.Count);
    }

    private void Later(Action action) => DispatcherQueue.TryEnqueue(() => action());

    /// <summary>Puts as many cards in the list as there's room for. Only those are kept up to date, because there can be thousands more.</summary>
    private void Hold()
    {
        var held = _all.Take(_room).ToList();
        NoteRow.ShowPages = _settings.LinkPreviews;
        foreach (var row in held.OfType<NoteRow>()) { row.Update(Store, Dark); row.Mark(Picking, _picks.Contains(row.Note)); }
        Arrange(_cards, held);
    }

    /// <summary>Makes the list hold these, moving only the ones that need it.</summary>
    private static void Arrange(ObservableCollection<object> cards, List<object> wanted)
    {
        var keep = wanted.ToHashSet();
        for (var i = cards.Count - 1; i >= 0; i--) if (!keep.Contains(cards[i])) cards.RemoveAt(i);
        for (var i = 0; i < wanted.Count; i++)
        {
            if (i < cards.Count && cards[i] == wanted[i]) continue;
            if (cards.IndexOf(wanted[i]) is >= 0 and var at) cards.RemoveAt(at);
            cards.Insert(i, wanted[i]);
        }
    }

    private bool _looking;
    /// <summary>Soon, adds more cards if you're getting near the last one, and lets go of the photos on those far away.</summary>
    private void LookAround()
    {
        if (_looking) return;
        _looking = DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            _looking = false;
            if (_scroller is not { ViewportHeight: > 0 and var seen } view || NoteList.ItemsPanelRoot is not CardPanel panel) return;
            var (top, bottom) = (view.VerticalOffset, view.VerticalOffset + seen);
            foreach (var card in panel.Children)
                if (card is ContentControl { Content: NoteRow row }) row.Far = card.ActualOffset.Y > bottom + seen * 2 || card.ActualOffset.Y + card.ActualSize.Y < top - seen * 2;
            if (_cards.Count >= _all.Count || view.ExtentHeight - bottom > seen * 1.5) return;
            _room = Math.Max(_room, _cards.Count) + Batch / 2; // A few at a time, so scrolling stays smooth.
            _refreshing = true;
            Hold();
            _refreshing = false;
        });
    }

    /// <summary>Scrolls the list just far enough to see a note's card, and the heading too if it's the first.</summary>
    private void ShowCard(object? row)
    {
        if (row == null || _scroller == null) return;
        NoteList.UpdateLayout();
        if (NoteList.ContainerFromItem(row) is not ListViewItem card) return;
        double top = card.ActualOffset.Y, bottom = top + card.ActualSize.Y, seen = _scroller.ViewportHeight, now = _scroller.VerticalOffset;
        if (_shown.Count > 0 && row == _shown[0]) top = 0;
        var to = top >= now && bottom <= now + seen ? now : bottom <= seen ? 0 : top < now || bottom - top > seen ? top : bottom + 12 - seen;
        if (to != now) _scroller.ChangeView(null, to, null);
    }

    private ScrollViewer? _scroller;
    private void OnListLoaded(object sender, RoutedEventArgs e)
    {
        if (_scroller != null || VisualTreeHelper.GetChildrenCount(NoteList) == 0 || VisualTreeHelper.GetChild(NoteList, 0) is not Border { Child: ScrollViewer all } || NoteList.ItemsPanelRoot is not CardPanel panel) return;
        _scroller = all;
        all.ViewChanged += (_, _) => LookAround();
        panel.Arranged += LookAround;
        LookAround();
    }

    private void OpenFirst()
    {
        OpenAt(0);
    }

    /// <summary>Opens the note in this place in the list, or nothing if notes aren't shown beside it.</summary>
    private void OpenAt(int at)
    {
        if (_settings.NoteBeside && _shown.Count > 0) Open(_shown[Math.Min(at, _shown.Count - 1)].Note); else Shut();
    }

    private void OnNoteSelected(object sender, SelectionChangedEventArgs e)
    {
        if (_refreshing) return;
        bool control = IsHeld(VirtualKey.Control), shift = IsHeld(VirtualKey.Shift);
        // Clicking the open card with Ctrl takes the list's own selection off it.
        var note = (NoteList.SelectedItem as NoteRow)?.Note ?? (control ? _note : null);
        if (note == null) return;
        if (control || shift) DispatcherQueue.TryEnqueue(() => PickWith(note, shift)); // The list can't change how it selects while it's selecting.
        else Open(note);
    }

    /// <summary>The arrow keys go to the card that's next to this one on the screen, which isn't always the next in order.</summary>
    private void OnListArrow(object sender, KeyRoutedEventArgs e)
    {
        if (e.OriginalSource is not ListViewItem { Content: NoteRow } here || Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Menu).HasFlag(CoreVirtualKeyStates.Down)) return;
        if (e.Key == VirtualKey.A && IsHeld(VirtualKey.Control)) { e.Handled = true; PickAll(); return; }
        if (e.Key == VirtualKey.Space && (Picking || IsHeld(VirtualKey.Control)) && here.Content is NoteRow { Note: var under }) { e.Handled = true; PickWith(under, IsHeld(VirtualKey.Shift)); return; }
        if (e.Key is not (VirtualKey.Up or VirtualKey.Down or VirtualKey.Left or VirtualKey.Right or VirtualKey.Home or VirtualKey.End)) return;
        e.Handled = true;
        if (NextTo(here, e.Key) is not { Content: NoteRow row } next) return;
        if (IsHeld(VirtualKey.Shift))
        {
            var from = ((NoteRow)here.Content).Note;
            if (!Picking) StartPicking(from);
            if (!Picking) return;
            if (!_picks.Contains(from)) Toggle(from);
            PickWith(row.Note, range: true);
            (NoteList.ContainerFromItem(row) as Control)?.Focus(FocusState.Keyboard);
            ShowCard(row);
            return;
        }
        if (NoteList.SelectionMode == ListViewSelectionMode.Single && !IsHeld(VirtualKey.Control)) { _stepping = true; NoteList.SelectedItem = row; }
        next.Focus(FocusState.Keyboard);
        ShowCard(row);
    }

    private ListViewItem? NextTo(ListViewItem here, VirtualKey key)
    {
        if (NoteList.ItemsPanelRoot is not { } panel) return null;
        var cards = panel.Children.OfType<ListViewItem>().Where(c => c.Content is NoteRow).ToList();
        if (key == VirtualKey.Home) return cards.FirstOrDefault();
        if (key == VirtualKey.End) return cards.LastOrDefault();
        var (at, size) = (here.ActualOffset, here.ActualSize);
        bool SameColumn(UIElement c) => Math.Abs(c.ActualOffset.X - at.X) < 2;
        if (key is VirtualKey.Up or VirtualKey.Down)
        {
            var side = key == VirtualKey.Down ? 1 : -1;
            // Past a heading there may be nothing in this column, so then it's the nearest in any other.
            return cards.Where(c => c != here && (c.ActualOffset.Y - at.Y) * side > 1)
                .OrderBy(c => SameColumn(c) ? 0 : 1).ThenBy(c => (c.ActualOffset.Y - at.Y) * side).ThenBy(c => Math.Abs(c.ActualOffset.X - at.X)).FirstOrDefault();
        }
        var way = key == VirtualKey.Right ? 1 : -1;
        bool Beside(UIElement c) => c.ActualOffset.Y < at.Y + size.Y - 1 && c.ActualOffset.Y + c.ActualSize.Y > at.Y + 1;
        return cards.Where(c => (c.ActualOffset.X - at.X) * way > 1 && Beside(c))
            .OrderBy(c => Math.Abs(c.ActualOffset.X - at.X)).ThenBy(c => Math.Abs(c.ActualOffset.Y - at.Y)).FirstOrDefault();
    }

    private void OnListKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != VirtualKey.Delete) return;
        if (Picking) { e.Handled = true; if (_picks.All(n => n.IsTrashed)) _ = DeletePicks(); else TrashPicks(); return; }
        if (_note == null)
        {
            if ((e.OriginalSource as ListViewItem)?.Content is not NoteRow { Note: var note }) return;
            e.Handled = true;
            if (note.IsTrashed || Store.IsLocked(note)) _ = DeleteForever(note); else Trash(note);
            return;
        }
        e.Handled = true;
        OnDelete(sender, e);
    }

    private void OnNoteMenu(UIElement sender, ContextRequestedEventArgs e)
    {
        var note = ((e.OriginalSource as FrameworkElement)?.DataContext as NoteRow ?? (e.OriginalSource as ListViewItem)?.Content as NoteRow ?? NoteList.SelectedItem as NoteRow)?.Note;
        if (note == null) return;
        var menu = new MenuFlyout();
        void Add(string text, string glyph, Action action)
        {
            var i = new MenuFlyoutItem { Text = text, Icon = new FontIcon { Glyph = glyph } };
            i.Click += (_, _) => action();
            menu.Items.Add(i);
        }
        if (_picks.Contains(note)) AddPickMenu(Add, () => menu.Items.Add(new MenuFlyoutSeparator()));
        else if (note.IsTrashed)
        {
            if (!Picking) Add("Select", "\uE762", () => StartPicking(note));
            Add("Restore", "\uE7A7", () => Untrash(note));
            Add("Delete forever", "\uE74D", () => _ = DeleteForever(note));
        }
        else if (Store.IsLocked(note))
        {
            Add("Remove lock", "\uE785", () => RemoveLock(note));
            menu.Items.Add(new MenuFlyoutSeparator());
            Add("Delete forever", "\uE74D", () => _ = DeleteForever(note));
        }
        else
        {
            if (!Picking) Add("Select", "\uE762", () => StartPicking(note));
            Add(note.IsPinned ? "Unpin" : "Pin", note.IsPinned ? "\uE77A" : "\uE718", () => SetPinned(note, !note.IsPinned));
            Add(note.IsArchived ? "Unarchive" : "Archive", "\uE7B8", () => SetArchived(note, !note.IsArchived));
            Add("Duplicate", "\uE8C8", () => Duplicate(note));
            if (!Picking) Add("Keep on top", "\uE8A7", () => KeepOnTop(note));
            Add("Lock", "\uE72E", () => _ = LockNotes([note]));
            menu.Items.Add(new MenuFlyoutSeparator());
            Add("Move to trash", "\uE74D", () => Trash(note));
        }
        e.Handled = true;
        if (e.TryGetPosition(sender, out var at)) menu.ShowAt(sender, at);
        else menu.ShowAt((e.OriginalSource as FrameworkElement) ?? NoteList);
    }

    // ---- What you can do to a note ------------------------------------------------------------

    private void OnNewHover(object sender, PointerRoutedEventArgs e) => Pencil.Rotation = Motion.On && e.GetCurrentPoint(NewButton).Position is var p && p.X >= 0 && p.Y >= 0 && p.X < NewButton.ActualWidth && p.Y < NewButton.ActualHeight ? -14 : 0;
    private void OnNew(SplitButton sender, SplitButtonClickEventArgs args) => New(_settings.StartWithChecklist);
    private void OnNewNote(object sender, RoutedEventArgs e) => New(false);
    private void OnNewList(object sender, RoutedEventArgs e) => New(true);

    internal void New(bool checklist) => New(label =>
    {
        var note = _section == Section.Locked ? Store.CreateLocked(checklist) : Store.Create(checklist, label);
        if (_settings.NoteColour != "default") note.Color = _settings.NoteColour;
        return note;
    }, _section == Section.Locked && Store.IsVaultOpen); // One made among locked notes is locked too.

    private void New(Func<string?, Note> make, bool stay = false)
    {
        if (_dialogOpen || !Leave()) return;
        var remind = _section == Section.Reminders; // A new note there is one to be reminded of.
        if (_section is Section.Reminders or Section.Archive or Section.Trash || _section == Section.Locked && !stay) { _section = Section.Notes; BuildNav(); }
        Go(_section, _label);
        var note = make(_label);
        Open(note);
        TitleBox.Focus(FocusState.Programmatic);
        if (remind) DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () => { if (_note == note) RemindMe(note); });
    }

    /// <summary>Changes a note, then updates everything on screen that shows it.</summary>
    private bool Act(Note note, Action change)
    {
        // Moving a note away closes it, and closing an empty note removes it.
        if (!Try(change)) return false;
        _lead = note;
        try { return Follow(note); }
        finally { _lead = null; }
    }

    private bool Follow(Note note)
    {
        if (note == _note && !Belongs(note))
        {
            var at = Math.Max(0, _shown.ToList().FindIndex(r => r.Note == note));
            if (!Leave()) return false;
            Refresh();
            OpenAt(at);
        }
        else { Refresh(); if (note == _note) ShowState(); }
        return true;
    }

    internal void SetPinned(Note note, bool pinned) => Act(note, () => Store.SetPinned(note, pinned));

    internal void SetArchived(Note note, bool archived)
    {
        var (pinned, was) = (note.IsPinned, note.IsArchived);
        if (Act(note, () => Store.SetArchived(note, archived))) Say(archived ? "Note archived" : "Note unarchived", () => PutBack(note, pinned, was));
    }

    internal void Trash(Note note)
    {
        var (pinned, archived) = (note.IsPinned, note.IsArchived);
        if (note.IsBlank) { if (note == _note && Leave()) { Refresh(); OpenFirst(); } return; }
        if (Act(note, () => Store.Trash(note))) Say("Note moved to trash", () => PutBack(note, pinned, archived));
    }

    internal void Untrash(Note note)
    {
        if (Act(note, () => Store.Untrash(note))) Say("Note restored");
    }

    private void PutBack(Note note, bool pinned, bool archived)
    {
        if (!Store.Has(note) || !Try(() => Store.PutBack(note, pinned, archived))) return;
        Refresh();
        if (Belongs(note) && _settings.NoteBeside) Open(note);
    }

    internal async Task DeleteForever(Note note)
    {
        if (await Ask("Delete this note forever?", "You can't undo this.", "Delete")) Remove(note);
    }

    internal void Remove(Note note)
    {
        var at = Math.Max(0, _shown.ToList().FindIndex(r => r.Note == note));
        if (!Try(() => Store.DeleteForever(new[] { note }))) return;
        if (note != _note) { Refresh(); return; }
        Shut(); Refresh();
        OpenAt(at);
    }

    private async void OnEmptyTrash(object sender, RoutedEventArgs e)
    {
        var count = Store.Notes.Count(n => n.IsTrashed);
        if (!await Ask("Empty the trash?", $"{(count == 1 ? "1 note" : $"{count} notes")} will be deleted. You can't undo this.", "Empty trash")) return;
        if (!Leave() || !Try(Store.EmptyTrash)) return;
        Refresh(); OpenFirst();
    }

    internal void Duplicate(Note note)
    {
        if (!Try(() => { Store.Save(note); note = Store.Duplicate(note); })) return;
        Refresh();
        if (_settings.NoteBeside || Reading) Open(note);
    }

    /// <summary>Gives the page the open note's colour. It blends when the note changes, but not when the whole window's colours do.</summary>
    private void Tint(bool blend = false)
    {
        Paper.BackgroundTransition = blend ? new BrushTransition { Duration = TimeSpan.FromMilliseconds(Motion.Arrive) } : null;
        Paper.Background = (_note != null ? Palette.Brush(_note.Color, Dark) : null) ?? Themed("SheetBrush");
        _drag?.Row.Colour(Paper.Background!);
    }

    private Brush? Themed(string key) => Palette.Theme(key, Dark);
}
