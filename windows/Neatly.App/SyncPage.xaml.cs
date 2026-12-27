using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core.Sync;

namespace NeatlyApp;

/// <summary>Turning sync on and off, and how it's going. The same steps as SyncScreen on Android.</summary>
public sealed partial class SyncPage : UserControl
{
    private MainWindow _window = null!;
    private SyncRunner _sync = null!;
    private string _devices = "?";

    public SyncPage() => InitializeComponent();

    internal void Attach(MainWindow window, SyncRunner sync)
    {
        (_window, _sync) = (window, sync);
        Steps.Children.Add(Step("1", "Share a folder between your devices", "Install a file syncing app such as Syncthing on each device. Make a new, empty folder and share it between them. Your notes only travel between your own devices."));
        Steps.Children.Add(Step("2", "Choose that folder in Neatly", "Neatly only puts its own encrypted files there."));
        Steps.Children.Add(Step("3", "Make a sync password", "Then do the same on your other devices, once this one's files have arrived there. Use the same folder and password."));
        _sync.StateChanged += Update;
        Update();
    }

    private static Style Look(string key) => (Style)Application.Current.Resources[key];

    /// <summary>One of the numbered steps.</summary>
    private Grid Step(string number, string title, string text)
    {
        var mark = new TextBlock { Text = number, Style = (Style)Resources["StepNumber"] };
        var words = new StackPanel { Spacing = 4, Children = { new TextBlock { Text = title, Style = Look("TitleText") }, new TextBlock { Text = text, Style = Look("QuietText") } } };
        Grid.SetColumn(words, 1);
        return new() { Style = (Style)Resources["Row"], ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { mark, words } };
    }

    /// <summary>A device or a setting, perhaps with a button.</summary>
    private Grid Row(string glyph, string title, string text, string? button = null, Func<Task>? click = null)
    {
        var row = new Grid { Style = (Style)Resources["Row"], ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } } };
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { new TextBlock { Text = title, Style = Look("BodyText"), FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold }, new TextBlock { Text = text, Style = Look("QuietText") } } };
        Grid.SetColumn(words, 1);
        row.Children.Add(new FontIcon { Glyph = glyph, FontSize = 20, VerticalAlignment = VerticalAlignment.Center }); row.Children.Add(words);
        if (button == null) return row;
        var b = new Button { Content = button, Padding = new(16, 6, 16, 6), VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(b, $"{button}, {title}");
        b.Click += async (_, _) => await click!();
        Grid.SetColumn(b, 2);
        row.Children.Add(b);
        return row;
    }

    /// <summary>Also called when the page is shown, because "2 min ago" gets old.</summary>
    internal void Update()
    {
        Off.Visibility = _sync.On ? Visibility.Collapsed : Visibility.Visible;
        Working.Visibility = _sync.On ? Visibility.Visible : Visibility.Collapsed;
        if (!_sync.On) { _devices = "?"; return; }

        Stopped.IsOpen = _sync.Problem != null;
        StatusCard.Visibility = _sync.Problem == null ? Visibility.Visible : Visibility.Collapsed;
        if (_sync.Problem is { } problem)
        {
            (string title, string message, string button, Func<Task> fix) = problem switch
            {
                SyncProblem.FolderMissing => ("The sync folder can't be found.", "It may have been moved, renamed or deleted. Your notes are safe on this PC.", "Choose folder", ChangeFolder),
                SyncProblem.OwnFilesMissing => ("This PC's files have gone from the folder.", "The folder may have been emptied, or this PC removed from sync. Nothing here was deleted.", "Put them back", () => Do(_sync.WriteAgain)),
                _ => ((string, string, string, Func<Task>))("Sync was set up twice.", "Another device started its own sync in this folder instead of joining. Fix it on just one of them. No notes are lost.", "Join the other device", JoinOthers),
            };
            (Stopped.Title, Stopped.Message) = (title, message);
            var action = new Button { Content = button };
            action.Click += async (_, _) => await fix();
            Stopped.ActionButton = action;
        }

        StatusRing.IsActive = _sync.Running;
        StatusIcon.Visibility = _sync.Running ? Visibility.Collapsed : Visibility.Visible;
        StatusIcon.Glyph = _sync.Failed ? "\uE7BA" : "\uE73E";
        var last = _sync.LastAt is { } at ? Times.Relative(at.ToUnixTimeMilliseconds()) : null;
        (StatusTitle.Text, StatusText.Text) =
            _sync.Running ? ("Syncing\u2026", "You can keep using Neatly.")
            : _sync.Failed ? ("Couldn't finish syncing", "Neatly will try again by itself." + (last != null ? $" It last worked {last}." : ""))
            : last != null ? ("Up to date", $"Synced {last}. Neatly syncs a few seconds after each change.")
            : ("Sync is on", "The first sync is about to start.");
        NowButton.IsEnabled = !_sync.Running;

        List<string> notices = [];
        if (_sync.Report is { } r)
        {
            if (r.PhotosWaiting > 0) notices.Add(r.PhotosWaiting == 1 ? "1 photo hasn't arrived yet." : $"{r.PhotosWaiting} photos haven't arrived yet.");
            if (r.NeedsUpdate) notices.Add("Another device has a newer Neatly. Update this one to get all of its changes.");
            if (r.TooBig.Count > 0) notices.Add(r.TooBig.Count == 1 ? "1 note is too long to sync." : $"{r.TooBig.Count} notes are too long to sync.");
            if (r.Unreadable.Count > 0) notices.Add("Some files in the folder can't be opened. The device that wrote them can replace them if you make a small change to those notes there.");
        }
        Notice.IsOpen = notices.Count > 0;
        Notice.Message = string.Join("\n", notices);

        // Only drawn again when something's different, so a button being used doesn't vanish.
        var devices = _sync.Report?.Devices ?? [];
        var look = _sync.Folder + string.Join("|", devices.Select(d => d.Id + d.Name + Seen(d)));
        if (look == _devices) return;
        _devices = look;
        Devices.Children.Clear();
        if (devices.Count == 0) Devices.Children.Add(Row("\uE8EA", "None yet", "On your other device, choose the same folder once this PC's files have arrived there."));
        foreach (var d in devices) Devices.Children.Add(Row("\uE8EA", d.Name ?? "Another device", Seen(d), "Remove", () => Remove(d)));
        Here.Children.Clear();
        Here.Children.Add(Row("\uE8B7", "Sync folder", _sync.Folder, "Change", ChangeFolder));
        Here.Children.Add(Row("\uE8D7", "Sync password", "If you've forgotten it, you can make a new one here.", "Change", ChangePassword));
        Here.Children.Add(Row("\uE7E8", "Turn off sync", "Your notes stay on every device.", "Turn off", TurnOff));
    }

    private static string Seen(OtherDevice d) => d.LastWrote is not { } at ? "Its files are still arriving."
        : $"Last seen {Times.Relative(at)}." + (at < DateTimeOffset.Now.AddDays(-60).ToUnixTimeMilliseconds() ? " Remove it if you don't use it any more." : "");

    // ---- What the buttons do -----------------------------------------------------------------

    /// <summary>Does something, and says so if it goes wrong.</summary>
    private async Task Do(Func<Task> work, string? done = null)
    {
        try { await work(); if (done != null) _window.Say(done); }
        catch (Exception e) when (e is SyncStoppedException or InvalidOperationException || MainWindow.IsStorageError(e)) { _window.Say(e.Message); }
        Update();
    }

    private async Task<string?> PickFolder() => (await new FolderPicker(_window.AppWindow.Id).PickSingleFolderAsync())?.Path;

    private async void OnNow(object sender, RoutedEventArgs e) => await Do(_sync.Run);

    private async void OnChoose(object sender, RoutedEventArgs e)
    {
        ChooseButton.IsEnabled = false;
        try { if (await PickFolder() is { } path) await Do(() => SetUp(path)); }
        finally { ChooseButton.IsEnabled = true; }
    }

    internal async Task SetUp(string path)
    {
        switch (await SyncRunner.Look(path))
        {
            case SyncRunner.Found.StillCopying: _window.Say("Your other device's files are still arriving. Try again in a minute."); break;
            case SyncRunner.Found.Notes:
                if (await AskPassword("Enter your sync password", "This folder has notes from another device. Type the sync password you made there. Notes from both devices are kept.", "Join", false, p => _sync.TurnOn(path, p, join: true))) _window.Say("Sync is on");
                break;
            default:
                if (await AskPassword("Make a sync password", "Everything in the folder is encrypted with it. You'll type the same password on your other devices. Neatly can't recover it, so keep it somewhere safe.\n\nIf Neatly already syncs on another device, cancel and wait for its files to appear in this folder first.",
                    "Turn on", true, p => _sync.TurnOn(path, p, join: false))) _window.Say("Sync is on");
                break;
        }
    }

    private async Task ChangeFolder() { if (await PickFolder() is { } path) await Do(() => _sync.ChangeFolder(path)); }

    private async Task ChangePassword()
    {
        if (await AskPassword("New sync password", "Devices that already sync carry on as they are. You'll need the new password to add another one, and the old one works until every device has synced again.", "Change", true, _sync.ChangePassword)) _window.Say("Sync password changed");
    }

    private Task JoinOthers() => AskPassword("Join your other devices", "Type the sync password of the devices you want to join. No notes are lost.", "Join", false, _sync.JoinOthers);

    private async Task TurnOff()
    {
        if (await _window.Ask("Turn off sync here?", "Your notes stay on this PC and on your other devices. Changes you make after this won't reach each other.", "Turn off")) await Do(_sync.TurnOff, "Sync is off");
    }

    private async Task Remove(OtherDevice d)
    {
        if (await _window.Ask($"Remove {d.Name ?? "this device"}?", "Do this for a device you don't use any more. Its notes are kept here. If you still use it, turn off sync on that device instead.", "Remove")) await Do(() => _sync.RemoveDevice(d.Id), "Device removed");
    }

    /// <summary>Asks for the sync password and uses it. Stays open while that happens, and if it's wrong.</summary>
    private async Task<bool> AskPassword(string title, string text, string button, bool isNew, Func<string, Task> use)
    {
        var box = new PasswordBox { Header = "Sync password" };
        var again = new PasswordBox { Header = "Type it again" };
        var body = new StackPanel { Spacing = 12, Children = { new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap }, box } };
        if (isNew) { box.PlaceholderText = $"At least {SyncKey.MinPassword} characters"; body.Children.Add(again); }
        var dialog = new ContentDialog { Title = title, Content = body, PrimaryButtonText = button, CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary, IsPrimaryButtonEnabled = false };
        void Check()
        {
            again.Description = again.Password.Length > 0 && again.Password != box.Password ? "Doesn't match" : null;
            dialog.IsPrimaryButtonEnabled = isNew ? box.Password.Length >= SyncKey.MinPassword && again.Password == box.Password : box.Password.Length > 0;
        }
        box.PasswordChanged += (_, _) => { box.Description = null; Check(); };
        again.PasswordChanged += (_, _) => Check();
        dialog.PrimaryButtonClick += async (_, e) =>
        {
            var wait = e.GetDeferral();
            dialog.IsPrimaryButtonEnabled = box.IsEnabled = again.IsEnabled = false;
            dialog.PrimaryButtonText = "Just a moment\u2026";
            try { await use(box.Password); }
            catch (SyncKey.WrongPasswordException) { e.Cancel = true; box.Description = "That isn't the sync password"; }
            catch (Exception x) when (x is ArgumentException or InvalidOperationException || MainWindow.IsStorageError(x)) { e.Cancel = true; box.Description = x.Message; }
            dialog.PrimaryButtonText = button;
            box.IsEnabled = again.IsEnabled = true;
            var said = box.Description; Check(); box.Description = said;
            wait.Complete();
        };
        return await _window.Show(dialog) == ContentDialogResult.Primary;
    }
}
