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

    /// <summary>Whether signing in with Google is offered, for the checks.</summary>
    internal bool OffersGoogle => GoogleCard.Visibility == Visibility.Visible && !FolderChoice.IsExpanded;

    internal void Attach(MainWindow window, SyncRunner sync)
    {
        (_window, _sync) = (window, sync);
        Steps.Children.Add(Step("1", "Share a folder between your devices", "Install a file syncing app such as Syncthing on each device. Make a new, empty folder and share it between them. Your notes only travel between your own devices."));
        Steps.Children.Add(Step("2", "Choose that folder in Neatly", "Neatly only puts its own encrypted files there."));
        Steps.Children.Add(Step("3", "Make a sync password", "Then do the same on your other devices, once this one's files have arrived there. Use the same folder and password."));
        if (Google.Client == null) { GoogleCard.Visibility = Visibility.Collapsed; FolderChoice.IsExpanded = true; }
        _sync.StateChanged += Update;
        Update();
    }

    private static Style Look(string key) => (Style)Application.Current.Resources[key];

    /// <summary>One of the numbered steps.</summary>
    private Grid Step(string number, string title, string text)
    {
        var mark = new TextBlock { Text = number, Style = Look("StepNumber") };
        var words = new StackPanel { Spacing = 4, Children = { new TextBlock { Text = title, Style = Look("TitleText") }, new TextBlock { Text = text, Style = Look("QuietText") } } };
        Grid.SetColumn(words, 1);
        return new() { Style = Look("SettingRow"), ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { mark, words } };
    }

    /// <summary>A device or a setting, perhaps with a button.</summary>
    private Grid Row(string glyph, string title, string text, string? button = null, Func<Task>? click = null)
    {
        var row = new Grid { Style = Look("SettingRow"), ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) }, new() { Width = GridLength.Auto } } };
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
                SyncProblem.SignedOut => ("Google needs you to sign in again.", $"Use the same account, {_sync.Place}. Your notes are safe on this PC, and changes sync once you're signed in.", "Sign in", SignInAgain),
                SyncProblem.StorageFull => ("Your Google storage is full.", "Free up some space in Google Drive, Gmail or Google Photos. Your notes are safe on this PC.", "Try again", () => Do(_sync.Run)),
                SyncProblem.OwnFilesMissing => (_sync.UsesGoogle ? "This PC's files have gone from Google Drive." : "This PC's files have gone from the folder.",
                    (_sync.UsesGoogle ? "Neatly's hidden data may have been deleted" : "The folder may have been emptied") + ", or this PC removed from sync. Nothing here was deleted.", "Put them back", () => Do(_sync.WriteAgain)),
                _ => ((string, string, string, Func<Task>))("Sync was set up twice.", "Another device started its own sync here instead of joining. Fix it on just one of them. No notes are lost.", "Join the other device", JoinOthers),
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
            : _sync.Failed ? (_sync.Offline ? "Can't reach Google Drive" : "Couldn't finish syncing", (_sync.Offline ? "Check your internet connection. " : "") + "Neatly will try again by itself." + (last != null ? $" It last worked {last}." : ""))
            : last != null ? ("Up to date", $"Synced {last}. Neatly syncs a few seconds after each change.")
            : ("Sync is on", "The first sync is about to start.");
        NowButton.IsEnabled = !_sync.Running;

        List<string> notices = [];
        if (_sync.Report is { } r)
        {
            if (r.PhotosWaiting > 0) notices.Add(r.PhotosWaiting == 1 ? "1 photo hasn't arrived yet." : $"{r.PhotosWaiting} photos haven't arrived yet.");
            if (r.NeedsUpdate) notices.Add("Another device has a newer Neatly. Update this one to get all of its changes.");
            if (r.TooBig.Count > 0) notices.Add(r.TooBig.Count == 1 ? "1 note is too long to sync." : $"{r.TooBig.Count} notes are too long to sync.");
            if (r.Unreadable.Count > 0) notices.Add("Some of the synced files can't be opened. The device that wrote them can replace them if you make a small change to those notes there.");
        }
        Notice.IsOpen = notices.Count > 0;
        Notice.Message = string.Join("\n", notices);

        // Only drawn again when something's different, so a button being used doesn't vanish.
        var devices = _sync.Report?.Devices ?? [];
        var look = _sync.Place + string.Join("|", devices.Select(d => d.Id + d.Name + Seen(d)));
        if (look == _devices) return;
        _devices = look;
        Devices.Children.Clear();
        if (devices.Count == 0) Devices.Children.Add(Row("\uE8EA", "None yet", _sync.UsesGoogle ? "On your other device, sign in with the same Google account, then type the same sync password." : "On your other device, choose the same folder once this PC's files have arrived there."));
        foreach (var d in devices) Devices.Children.Add(Row("\uE8EA", d.Name ?? "Another device", Seen(d), "Remove", () => Remove(d)));
        Here.Children.Clear();
        Here.Children.Add(_sync.UsesGoogle ? Row("\uE753", "Google account", _sync.Place) : Row("\uE8B7", "Sync folder", _sync.Place, "Change", ChangeFolder));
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
        catch (Exception e) when (IsExpected(e)) { _window.Say(Words(e)); }
        Update();
    }

    private static bool IsExpected(Exception e) => e is SyncStoppedException or UnreachableException or GoogleAccount.NotSignedInException or InvalidOperationException or ArgumentException || MainWindow.IsStorageError(e);
    private static string Words(Exception e) => e is not SyncStoppedException s ? e.Message : s.Problem switch
    {
        SyncProblem.SignedOut => "Google needs you to sign in again.",
        SyncProblem.StorageFull => "Your Google storage is full.",
        _ => "Sync has stopped.",
    };

    private async Task<string?> PickFolder() => (await new FolderPicker(_window.AppWindow.Id).PickSingleFolderAsync())?.Path;

    private async void OnNow(object sender, RoutedEventArgs e) => await Do(_sync.Run);

    private async void OnChoose(object sender, RoutedEventArgs e)
    {
        ChooseButton.IsEnabled = false;
        try { if (await PickFolder() is { } path) await Do(() => SetUp(path)); }
        finally { ChooseButton.IsEnabled = true; }
    }

    private async void OnGoogle(object sender, RoutedEventArgs e)
    {
        GoogleButton.IsEnabled = false;
        try { await Do(StartWithGoogle); }
        finally { GoogleButton.IsEnabled = true; }
    }

    internal async Task StartWithGoogle() { if (await SignIn() is { } place) await SetUp(place); }

    /// <summary>After <see cref="SyncProblem.SignedOut"/>.</summary>
    internal Task SignInAgain() => Do(async () =>
    {
        var was = _sync.Place;
        if (await SignIn(was) is not { } place) return;
        // Another account would have none of the other devices, and look as if this PC's files had gone.
        if (!string.Equals(place.Name, was, StringComparison.OrdinalIgnoreCase)) { _window.Say($"That was {place.Name}. Sign in as {was}, or turn off sync to use another account."); return; }
        await _sync.ChangeFolder(place);
    });

    /// <summary>Has the person sign in with their browser. Null if they change their mind.</summary>
    private async Task<SyncPlace?> SignIn(string? email = null)
    {
        if (Google.Client is not { } client) throw new GoogleAccount.NotSignedInException("This copy of Neatly was made without Google sign-in.");
        using var stop = new CancellationTokenSource(TimeSpan.FromMinutes(15));
        Uri? page = null;
        void Open(Uri to)
        {
            page = to;
            try { Google.OpenBrowser(to); }
            catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException) { throw new GoogleAccount.NotSignedInException("Neatly couldn't open your browser."); }
        }
        var ring = new ProgressRing { Width = 24, Height = 24 };
        var words = new TextBlock { Text = "Sign in on the page that just opened, and allow Neatly to keep its own data in your Google Drive. Then come back here.", TextWrapping = TextWrapping.Wrap };
        Grid.SetColumn(words, 1);
        var dialog = new ContentDialog
        {
            Title = "Finish in your browser", CloseButtonText = "Cancel", SecondaryButtonText = "Open the page again",
            Content = new Grid { ColumnSpacing = 16, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { ring, words } },
        };
        dialog.SecondaryButtonClick += (_, e) => { e.Cancel = true; try { if (page != null) Open(page); } catch (GoogleAccount.NotSignedInException) { /* The first page may still be there. */ } };
        var opened = new TaskCompletionSource();
        dialog.Opened += (_, _) => opened.TrySetResult();
        async Task Wait() { await _window.Show(dialog); stop.Cancel(); }
        var waiting = Wait();
        try
        {
            var account = await GoogleAccount.SignIn(Google.Http, client, Open, email, stop.Token);
            var place = await SyncPlace.Of(account, stop.Token);
            _window.ComeForward();
            return place;
        }
        catch (OperationCanceledException) { return null; }
        finally
        {
            await Task.WhenAny(opened.Task, waiting); // It can't be hidden before it's open.
            dialog.Hide();
            await waiting;
        }
    }

    internal async Task SetUp(SyncPlace place)
    {
        var google = place.IsGoogle;
        switch (await SyncRunner.Look(place))
        {
            case SyncRunner.Found.StillCopying: _window.Say("Your other device's files are still arriving. Try again in a minute."); break;
            case SyncRunner.Found.Notes:
                if (await AskPassword("Enter your sync password", (google ? $"{place.Name} already has notes from another device." : "This folder has notes from another device.") + " Type the sync password you made there. Notes from both devices are kept.", "Join", false, p => _sync.TurnOn(place, p, join: true))) _window.Say("Sync is on");
                break;
            default:
                if (await AskPassword("Make a sync password", (google ? $"You're signed in as {place.Name}. Everything Neatly keeps there" : "Everything in the folder") + " is encrypted with this password. You'll type the same one on your other devices. Neatly can't recover it, so keep it somewhere safe."
                    + (google ? "" : "\n\nIf Neatly already syncs on another device, cancel and wait for its files to appear in this folder first."),
                    "Turn on", true, p => _sync.TurnOn(place, p, join: false))) _window.Say("Sync is on");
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
            catch (Exception x) when (IsExpected(x)) { e.Cancel = true; box.Description = Words(x); }
            dialog.PrimaryButtonText = button;
            box.IsEnabled = again.IsEnabled = true;
            var said = box.Description; Check(); box.Description = said;
            wait.Complete();
        };
        return await _window.Show(dialog) == ContentDialogResult.Primary;
    }
}
