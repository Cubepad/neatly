using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>Reminders while the window is open: showing them on time, choosing one for a note, and what's coming up.</summary>
public sealed partial class MainWindow
{
    private readonly DispatcherTimer _remindTimer = new();
    private Reminding _reminding = null!;
    private long? _wakeAt;
    private bool _wakeKnown;
    private Task _waking = Task.CompletedTask;

    internal bool RemindersAllowed => _reminding.Allowed;
    internal static async Task OpenNotificationSettings() => await Launcher.LaunchUriAsync(new("ms-settings:notifications"));

    // ---- Showing them on time ----------------------------------------------------------------

    private void StartReminders(string folder)
    {
        _reminding = Reminding.For(folder);
        _remindTimer.Tick += (_, _) => CheckReminders();
        // Something changed, and it may have been a reminder.
        Store.Changed += () => Soon(0.5);
        CheckReminders();
    }

    private void Soon(double seconds)
    {
        if (_remindTimer.IsEnabled && _remindTimer.Interval.TotalSeconds <= seconds) return;
        _remindTimer.Stop();
        _remindTimer.Interval = TimeSpan.FromSeconds(seconds);
        _remindTimer.Start();
    }

    /// <summary>Shows what's due, then waits for the next.</summary>
    internal void CheckReminders()
    {
        _remindTimer.Stop();
        bool any = false, refused = false;
        Try(() =>
        {
            foreach (var due in Store.DueReminders())
            {
                if (!_reminding.Show(due, _settings.RemindersShowText && !Store.IsLocked(due.Note))) { refused = true; continue; }
                Store.WentOff(due.Note);
                any = true;
            }
        });
        if (any) { Refresh(); ShowState(); }
        _reminding.Tidy(Store);
        var next = refused ? Reminding.Later : Store.NextReminder;
        Wake(next);
        _remindTimer.Stop();
        // A PC that's been asleep doesn't count that time, so look at the clock every minute.
        if (next != null) Soon(Math.Clamp((next.Value - NoteStore.Now) / 1000.0, 0.05, 60));
    }

    /// <summary>Has Windows start Neatly for the next one, in case it's closed by then.</summary>
    private void Wake(long? next)
    {
        if (_wakeKnown && next == _wakeAt || !_wakeKnown && next == null && _prefs["wakes"] == 0) return;
        (_wakeAt, _wakeKnown) = (next, true);
        if (_prefs["wakes"] != (next == null ? 0 : 1)) { _prefs["wakes"] = next == null ? 0 : 1; _prefs.Save(); }
        _waking = _waking.ContinueWith(_ => _reminding.WakeAt(next), TaskScheduler.Default);
    }

    private void StopReminders()
    {
        _remindTimer.Stop();
        try { Store.ExpectReminders(); Wake(Store.NextReminder); } // Syncing may have brought one just now.
        catch (Exception e) when (IsStorageError(e)) { /* What Windows was told last still stands. */ }
        _waking.Wait(TimeSpan.FromSeconds(10));
    }

    /// <summary>Does what a notification was clicked for.</summary>
    internal void Follow(Link link)
    {
        if (_store == null || Store.NoteById(link.Id) is not { } note) return;
        if (link.Action == Link.Open) { CloseViewer(); if (Store.IsLocked(note) && !Store.IsVaultOpen) _ = ShowThen(note); else Reveal(note); return; }
        if (!Try(() => Away.Do(Store, note, link))) return;
        Refresh();
        if (note == _note) ShowState();
        CheckReminders();
    }

    private async Task ShowThen(Note note) { GoToLocked(); if (await OpenLocked()) Reveal(note); }

    // ---- The list ----------------------------------------------------------------------------

    private readonly RowGroup[] _days = [new("Overdue"), new("Today"), new("Tomorrow"), new("Later")];

    private List<object> ByDay(List<NoteRow> rows)
    {
        var all = new List<object>();
        foreach (var g in rows.GroupBy(r => r.Note.ReminderAt < NoteStore.Now ? 0 : Math.Clamp(Times.DaysUntil(DateOnly.FromDateTime(Times.Here(r.Note.ReminderAt ?? 0))) + 1, 1, 3)))
        {
            _days[g.Key].Count = g.Count();
            all.Add(_days[g.Key]);
            all.AddRange(g);
        }
        return all;
    }

    private List<(string, string, string, string, bool)> _coming = [];

    /// <summary>The next few reminders, above all notes. Ones that were missed leave after a day, but stay in Reminders.</summary>
    private void ShowComingUp()
    {
        var show = _section == Section.Notes && !Searching && Type == NoteType.All;
        var next = show ? Store.WithReminders.Where(n => n.ReminderAt > NoteStore.Now - 86_400_000).Take(8).ToList() : [];
        var coming = next.Select(n => (n.Id, Name(n), $"{Times.Here(n.ReminderAt!.Value):t}", n.ReminderAt < NoteStore.Now ? "Overdue" : Times.ReminderDay(n.ReminderAt.Value), Dark)).ToList();
        ComingUp.Visibility = coming.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (coming.SequenceEqual(_coming)) return;
        _coming = coming;
        ComingUpCards.Children.Clear();
        foreach (var (id, name, time, day, _) in coming)
        {
            var late = day == "Overdue";
            TextBlock Words(string text, string style) => new() { Text = text, Style = (Style)Application.Current.Resources[style], TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis };
            var when = Words(time, "BodyText");
            (when.FontWeight, when.Foreground) = (Microsoft.UI.Text.FontWeights.SemiBold, Themed(late ? "SystemFillColorCriticalBrush" : "OnSoftBrush"));
            var block = new Border { Child = when, Padding = new(10, 0, 10, 0), MinWidth = 64, Background = Themed(late ? "SystemFillColorCriticalBackgroundBrush" : "SoftBrush"), CornerRadius = (CornerRadius)Application.Current.Resources["ControlCornerRadius"] };
            (when.VerticalAlignment, when.HorizontalAlignment) = (VerticalAlignment.Center, HorizontalAlignment.Center);
            var title = Words(name, "BodyText"); title.FontWeight = Microsoft.UI.Text.FontWeights.SemiBold;
            var words = new StackPanel { Children = { title, Words(day, "SmallText") }, VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(words, 1);
            var card = new Button
            {
                Width = 216, Padding = new(6), HorizontalContentAlignment = HorizontalAlignment.Stretch, VerticalContentAlignment = VerticalAlignment.Stretch,
                Background = Themed("CardBrush"), BorderBrush = Themed("CardStrokeBrush"), CornerRadius = (CornerRadius)Application.Current.Resources["OverlayCornerRadius"],
                Content = new Grid { ColumnSpacing = 10, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { block, words } },
            };
            AutomationProperties.SetName(card, $"{name}, {day}, {time}");
            card.Click += (_, _) => { if (Store.NoteById(id) is { } note) Open(note); };
            ComingUpCards.Children.Add(card);
        }
    }

    private static string Name(Note n) => Reminding.Words(n, true).Title is var t && t != "Reminder" ? t : n.IsChecklist ? "Checklist" : n.Photos.Count > 0 ? "Photo" : "Untitled";

    // ---- Choosing one ------------------------------------------------------------------------

    private void ShowReminder(Note n)
    {
        ReminderChip.Visibility = n.ReminderAt != null && !n.IsTrashed ? Visibility.Visible : Visibility.Collapsed;
        if (n.ReminderAt is not { } at) return;
        ReminderChipIcon.Glyph = n.Repeat == Repeats.None ? "\uEA8F" : "\uE8EE";
        ReminderChipText.Text = Times.Reminder(at) + (n.Repeat == Repeats.None ? "" : ", " + Repeats.Name(n.Repeat).ToLower());
        ReminderChip.Style = (Style)Root.Resources[at < NoteStore.Now ? "LateChip" : Times.DaysUntil(DateOnly.FromDateTime(Times.Here(at))) <= 1 ? "SoonChip" : "DueChip"];
        AutomationProperties.SetName(ReminderChip, "Reminder, " + ReminderChipText.Text);
    }

    private void OnRemind(object sender, RoutedEventArgs e) { if (_note != null) RemindMe(_note); }
    private void OnRemindChip(object sender, RoutedEventArgs e) { if (_note != null) RemindMe(_note, ReminderChip); }

    internal void SetReminder(Note note, long? at, string repeat)
    {
        if (at <= NoteStore.Now && at != note.ReminderAt) { Say("That time has already passed"); return; }
        if (!Act(note, () => Store.SetReminder(note, at, repeat))) return;
        CheckReminders();
        if (at == null) { Say("Reminder removed"); return; }
        var said = $"Reminder set for {Times.ReminderInLine(note.ReminderAt!.Value)}" + (repeat == Repeats.None ? "" : ", " + Repeats.Name(repeat).ToLower());
        if (RemindersAllowed) Say(said);
        else Say(said + ". Notifications from Neatly are turned off in Windows, so you won't see it.", () => _ = OpenNotificationSettings(), "Turn on");
    }

    /// <summary>Opens the choices for when to be reminded of a note. The same ones as on Android.</summary>
    internal Flyout RemindMe(Note note, FrameworkElement? from = null)
    {
        SaveNow();
        var flyout = new Flyout { Placement = FlyoutPlacementMode.Bottom };
        var repeat = note.ReminderAt == null ? Repeats.None : note.Repeat;
        void Choose(long? at, string? again = null) { flyout.Hide(); if (Store.Has(note) && !note.IsTrashed) SetReminder(note, at, at == null ? Repeats.None : again ?? repeat); }
        TextBlock Words(string text, string style) => new() { Text = text, Style = (Style)Application.Current.Resources[style], TextWrapping = TextWrapping.Wrap };
        Button Wide(UIElement content, string name, Action click)
        {
            var b = new Button { Content = content, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch, Padding = new(12, 8, 12, 9) };
            AutomationProperties.SetName(b, name);
            b.Click += (_, _) => click();
            return b;
        }
        var all = new StackPanel { Width = 320, Spacing = 8 };
        all.Children.Add(Words("Remind me", "TitleText"));
        if (note.ReminderAt is { } now) all.Children.Add(Words($"{(now < NoteStore.Now ? "Was due" : "Set for")} {Times.ReminderInLine(now)}" + (note.Repeat == Repeats.None ? "" : ", " + Repeats.Name(note.Repeat).ToLower()), "QuietText"));

        // In your own words.
        var typed = new TextBox { PlaceholderText = "tomorrow 6pm, in 20 min", MaxLength = 80 };
        AutomationProperties.SetName(typed, "When, in your own words");
        var hint = Words("Type when, then press Enter", "SmallText");
        AutomationProperties.SetLiveSetting(hint, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        typed.TextChanged += (_, _) =>
        {
            var found = TypedTime.Parse(typed.Text, NoteStore.Now);
            hint.Text = typed.Text.Trim().Length == 0 ? "Type when, then press Enter" : found == null ? "Not sure when that is. Try \u201Ctomorrow 9am\u201D." : Times.Reminder(found.At) + (found.Repeat == null ? "" : ", " + Repeats.Name(found.Repeat).ToLower());
            hint.Foreground = Themed(found != null ? "TealBrush" : "TextFillColorSecondaryBrush");
        };
        typed.KeyDown += (_, k) =>
        {
            if (k.Key != VirtualKey.Enter) return;
            k.Handled = true;
            if (TypedTime.Parse(typed.Text, NoteStore.Now) is { } found) Choose(found.At, found.Repeat);
        };
        all.Children.Add(new StackPanel { Spacing = 4, Children = { typed, hint } });

        // A time written in the note itself, such as "Call Sam tomorrow at 6".
        var text = note.Title + "\n" + (note.IsChecklist ? string.Join('\n', note.Items.Where(i => !i.Checked).Select(i => i.Text)) : RichText.Strip(note.Content));
        if (TypedTime.Parse(text, NoteStore.Now, strict: true) is { } written && written.At != note.ReminderAt)
            all.Children.Add(Wide(new StackPanel { Children = { Words(Times.Reminder(written.At), "BodyText"), Words($"From \u201C{text.Substring(written.Start, written.Length).ReplaceLineEndings(" ").Trim()}\u201D in your note", "SmallText") } },
                "From your note, " + Times.Reminder(written.At), () => Choose(written.At, written.Repeat)));

        var choices = new StackPanel { Spacing = 4 };
        foreach (var (name, at) in ReminderPresets.At(NoteStore.Now))
        {
            var time = Words(Times.Reminder(at), "SmallText");
            (time.HorizontalAlignment, time.VerticalAlignment) = (HorizontalAlignment.Right, VerticalAlignment.Center);
            choices.Children.Add(Wide(new Grid { Children = { Words(name, "BodyText"), time } }, $"{name}, {Times.Reminder(at)}", () => Choose(at)));
        }
        all.Children.Add(choices);

        var start = Times.Here(note.ReminderAt is { } set && set > NoteStore.Now ? set : ReminderPresets.At(NoteStore.Now).First().At);
        var date = new CalendarDatePicker { Date = new DateTimeOffset(start), MinDate = DateTimeOffset.Now.Date, HorizontalAlignment = HorizontalAlignment.Stretch };
        var clock = new TimePicker { SelectedTime = new(start.Hour, start.Minute, 0), HorizontalAlignment = HorizontalAlignment.Stretch, MinWidth = 0 };
        AutomationProperties.SetName(date, "Date"); AutomationProperties.SetName(clock, "Time");
        var use = new Button { Content = "Set reminder", Style = (Style)Application.Current.Resources["AccentButtonStyle"], HorizontalAlignment = HorizontalAlignment.Stretch };
        use.Click += (_, _) => { if (date.Date is { } d && clock.SelectedTime is { } t) Choose(new DateTimeOffset(d.Date + t).ToUnixTimeMilliseconds()); };
        all.Children.Add(new Expander { Header = "Pick a date and time", HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch, Content = new StackPanel { Spacing = 8, Children = { date, clock, use } } });

        var often = new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch, Header = "Repeat" };
        foreach (var (_, name) in Repeats.All) often.Items.Add(name);
        often.SelectedIndex = Array.FindIndex(Repeats.All, r => r.Key == repeat);
        // With a time already chosen, this changes that one. Otherwise it's for the time you choose next.
        often.SelectionChanged += (_, _) => { repeat = Repeats.All[Math.Max(0, often.SelectedIndex)].Key; if (note.ReminderAt is { } same && repeat != note.Repeat) Choose(same); };
        all.Children.Add(often);
        if (note.ReminderAt != null)
        {
            var none = new Button { Content = "Remove reminder", HorizontalAlignment = HorizontalAlignment.Stretch };
            none.Click += (_, _) => Choose(null);
            all.Children.Add(none);
        }
        flyout.Content = new ScrollViewer { Content = all, Padding = new(0, 0, 4, 0), MaxHeight = 620 };
        flyout.ShowAt(from ?? RemindButton);
        return flyout;
    }
}
