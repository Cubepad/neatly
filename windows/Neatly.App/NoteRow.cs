using System.ComponentModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>A heading in the list. There are only headings when some notes are pinned.</summary>
public sealed partial class RowGroup(string name) : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public string Name { get; } = name;
    public string Number => _count.ToString();
    private int _count;
    /// <summary>How many notes are under it.</summary>
    internal int Count { set { if (value == _count) return; _count = value; PropertyChanged?.Invoke(this, new(nameof(Number))); } }
    public override string ToString() => $"{Name}, {_count}";
}

/// <summary>A checklist item, as shown on its note's card.</summary>
public sealed partial class RowItem(string text, bool done, int indent, string due, bool late)
{
    public string Due { get; } = due;
    public Visibility HasDue { get; } = due.Length > 0 && !late ? Visibility.Visible : Visibility.Collapsed;
    public Visibility IsLate { get; } = late ? Visibility.Visible : Visibility.Collapsed;
    public string Text { get; } = text;
    public Thickness Indent { get; } = new(Math.Min(indent, 2) * 18, 0, 0, 0);
    public Thickness Edge { get; } = new(done ? 0 : 1.5);
    public Visibility Ticked { get; } = done ? Visibility.Visible : Visibility.Collapsed;
    public double Fade { get; } = done ? 0.55 : 1;
    public Windows.UI.Text.TextDecorations Line { get; } = done ? Windows.UI.Text.TextDecorations.Strikethrough : Windows.UI.Text.TextDecorations.None;
}

/// <summary>How much a card shows. It depends on Settings and on whether cards sit side by side.</summary>
internal readonly record struct CardLook(int Lines, int Items, int TitleLines, int Labels);

/// <summary>How a note looks in the list.</summary>
public sealed partial class NoteRow(Note note, Func<string, Task<ImageSource?>> loadPhoto, Func<string, double?> photoRatio, Func<Note, string, Func<bool>, Task<SeenPage?>> loadPage) : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public Note Note { get; } = note;

    internal static CardLook Look { get; set; } = new(5, 5, 2, 2);
    public int Lines => Look.Lines;
    /// <summary>With nothing below it, the title is the note, so it gets the room.</summary>
    public int TitleLines => Preview.Length == 0 && _items.Count == 0 && Note.Photos.Count == 0 ? Math.Max(2, Look.Lines - 1) : Look.TitleLines;
    /// <summary>The first photo's width divided by its height, so its card is the right size before it has loaded.</summary>
    public double PhotoRatio => Note.Photos.FirstOrDefault() is { } name ? photoRatio(name) ?? 4 / 3.0 : 4 / 3.0;

    public string Title { get; private set; } = "";
    public string Preview { get; private set; } = "";
    public string When { get; private set; } = "";
    public string Done { get; private set; } = "";
    public double DoneShare { get; private set; }
    public IReadOnlyList<RowItem> Items { get; private set; } = [];
    public IReadOnlyList<LabelChip> Labels { get; private set; } = [];
    public Visibility HasItems { get; private set; }
    public Visibility HasPreview { get; private set; }
    public Visibility Pinned { get; private set; }
    /// <summary>When its reminder is, with a bell, or two arrows if it repeats.</summary>
    public string Reminder { get; private set; } = "";
    public string ReminderIcon => Note.Repeat == Repeats.None ? "\uEA8F" : "\uE8EE";
    public Visibility HasReminder { get; private set; }
    public Visibility HasLateReminder { get; private set; }
    public Brush? Fill { get; private set; }
    public Visibility HasPhoto => Note.Photos.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

    public string PhotoCount => Note.Photos.Count.ToString();
    /// <summary>With nothing to write under it, the photo fills the card, with the same edge all round.</summary>
    public Visibility HasText { get; private set; }
    public Thickness PhotoEdge => new(6, 6, 6, HasText == Visibility.Visible ? 0 : 6);
    public Visibility PinnedPhoto => HasText == Visibility.Visible || HasBox == Visibility.Visible ? Visibility.Collapsed : Pinned;
    public Visibility HasMorePhotos => Note.Photos.Count > 1 ? Visibility.Visible : Visibility.Collapsed;

    /// <summary>While several notes are being selected, every card has a box to tick.</summary>
    public Visibility HasBox { get; private set; } = Visibility.Collapsed;
    public Visibility IsPicked { get; private set; } = Visibility.Collapsed;
    public Thickness BoxEdge => new(IsPicked == Visibility.Visible ? 0 : 1.5);
    internal void Mark(bool picking, bool picked)
    {
        var (box, tick) = (picking ? Visibility.Visible : Visibility.Collapsed, picked ? Visibility.Visible : Visibility.Collapsed);
        if (box == HasBox && tick == IsPicked) return;
        (HasBox, IsPicked) = (box, tick);
        foreach (var p in (string[])[nameof(HasBox), nameof(IsPicked), nameof(BoxEdge), nameof(PinnedPhoto)]) PropertyChanged?.Invoke(this, new(p));
    }

    private const int KeepPhotos = 60;
    private static readonly List<NoteRow> Loaded = [];
    private ImageSource? _photo;
    private string? _photoName, _photoShown;

    private bool _far;
    /// <summary>Whether its card is well out of sight. Those can let go of their photos.</summary>
    internal bool Far { get => _far; set { if (value == _far) return; _far = value; if (!value && Note.Photos.FirstOrDefault() != _photoName) PropertyChanged?.Invoke(this, new(nameof(Photo))); if (!value) AskForPage(); else if (_pagePicture != null) { _pagePicture = null; PropertyChanged?.Invoke(this, new(nameof(PagePicture))); } } }

    /// <summary>The first photo. Only loaded for cards in the list that aren't far away.</summary>
    public ImageSource? Photo
    {
        get
        {
            if (Note.Photos.FirstOrDefault() is var name && name != _photoName && !(_far && name != null))
            {
                _photoName = name;
                if (name != _photoShown) _photo = null; // The same one is only being loaded again, larger.
                if (name != null) _ = Load(name);
            }
            return _photo;
        }
    }

    private async Task Load(string name)
    {
        if (await loadPhoto(name) is not { } photo || name != _photoName) return;
        (_photo, _photoShown) = (photo, name);
        // Long lists don't hold on to every photo they've ever shown: a row asks again when it comes back.
        Loaded.Remove(this); Loaded.Add(this);
        if (Loaded.Count > KeepPhotos && (Loaded.Find(r => r._far) ?? (Loaded.Count > KeepPhotos * 3 ? Loaded[0] : null)) is { } old)
        {
            (old._photo, old._photoName, old._photoShown) = (null, null, null);
            Loaded.Remove(old);
            if (old._far) old.PropertyChanged?.Invoke(old, new(nameof(Photo)));
        }
        PropertyChanged?.Invoke(this, new(nameof(Photo)));
    }

    // ---- The first page it links to ----------------------------------------------------------------

    /// <summary>Whether link previews are on in Settings.</summary>
    internal static bool ShowPages { get; set; } = true;
    public Visibility HasPage { get; private set; } = Visibility.Collapsed;
    /// <summary>A note that's only a link shows the page's picture large. Anything else has a row for the page under its text.</summary>
    public Visibility HasBigPage => HasPage == Visibility.Visible && _bare && _page != null && _ratio > 0 ? Visibility.Visible : Visibility.Collapsed;
    public Visibility HasPageRow => HasBigPage == Visibility.Visible ? Visibility.Collapsed : HasPage;
    /// <summary>The picture's width divided by its height, unless that would make the card very tall or flat.</summary>
    public double PageRatio => Math.Clamp(_ratio, 1.2, 2.4);
    public Brush? PagePicture => _pagePicture;
    private bool _bare;
    private double _ratio;
    public string PageTitle { get; private set; } = "";
    public string PageAbout { get; private set; } = "";
    /// <summary>Until there's a picture, or if there's none, the site's first letter stands in for it.</summary>
    public string PageLetter { get; private set; } = "";
    public Brush? PageFill { get; private set; }
    private string? _searched, _link, _pageUrl, _asking;
    private LinkPreview? _page;
    private Brush? _pagePicture;

    /// <summary>The first web address in its text. Looked for again only when the text has changed.</summary>
    private string? Link()
    {
        if (_searched != Note.Content) (_searched, _link) = (Note.Content, RichText.LinkSpans(Note.Content).Select(l => l.Url).FirstOrDefault());
        return _link;
    }

    private static string Host(string url) => Uri.TryCreate(url, UriKind.Absolute, out var at) ? LinkPreviews.Host(at) : url;

    private void ShowPage(string? url, bool dark)
    {
        if (url != _pageUrl) (_pageUrl, _page, _pagePicture, _ratio) = (url, null, null, 0);
        HasPage = url == null ? Visibility.Collapsed : Visibility.Visible;
        (PageTitle, PageAbout, PageLetter, PageFill) = ("", "", "", null);
        if (url == null) return;
        var (host, address) = (Host(url), url[(url.IndexOf("://", StringComparison.Ordinal) + 3)..].TrimEnd('/'));
        PageTitle = _page?.Title ?? address;
        var site = _page?.Site is { Length: > 0 } s ? s : host;
        PageAbout = Title == host && _page?.Description is { } about ? about : site != PageTitle ? site : "Web page";
        PageLetter = _pagePicture == null ? host[..1].ToUpperInvariant() : "";
        PageFill = _pagePicture == null ? Palette.Theme("MintBrush", dark) : _pagePicture;
        if (HasBigPage == Visibility.Visible)
        {
            // The page's title is the card's, or is under the note's own.
            if (Note.Title.Trim().Length == 0) Title = PageTitle; else if (!PageTitle.Equals(Title, StringComparison.OrdinalIgnoreCase)) Preview = PageTitle;
            PageAbout = PageTitle == host ? "Web page" : site;
        }
        AskForPage();
    }

    private bool _darkPage;
    /// <summary>Reads the page, unless the card is out of sight.</summary>
    private async void AskForPage()
    {
        if (_pageUrl is not { } url || _far || _page != null && (_pagePicture != null || _ratio == 0) || _asking == url) return;
        _asking = url;
        var found = await loadPage(Note, url, () => url == _pageUrl && !_far);
        if (_asking == url) _asking = null;
        if (found == null || url != _pageUrl) return;
        (_page, _pagePicture, _ratio) = (found.Page, found.Picture, found.Ratio);
        ShowPage(url, _darkPage);
        HasPreview = Preview.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        PropertyChanged?.Invoke(this, new(null));
    }

    /// <summary>It's arrived, or its card has grown, so load it again.</summary>
    public void ForgetPhoto() => _photoName = null;

    /// <summary>Screen readers read this out for the row.</summary>
    public override string ToString() => string.Join(", ", ((IEnumerable<string>)[HasBox == Visibility.Collapsed ? "" : IsPicked == Visibility.Visible ? "Selected" : "Not selected", Title, Pinned == Visibility.Visible ? "pinned" : "", Reminder.Length > 0 ? "reminder " + Reminder : "", Preview, PageTitle.Length > 0 && PageTitle != Title && PageTitle != Preview ? "links to " + PageTitle : "", _left, _count, When, .. _labels.Select(l => l.Name)]).Where(s => s.Length > 0));
    private List<(string, bool Checked, int Indent, string Due, bool Late)> _items = [];
    private string _left = "", _count = "";
    private List<LabelChip> _labels = [];
    private int _most;

    public void Update(NoteStore store, bool dark)
    {
        static string Line(string s) => s.ReplaceLineEndings(" ").Trim();
        var items = Note.Items;
        var body = Note.IsChecklist
            ? string.Join(", ", items.Where(i => !i.Checked && i.Text.Length > 0).Select(i => i.Text).Take(8))
            : RichText.Strip(Note.Content.Length > 900 ? Note.Content[..900] : Note.Content);
        var url = ShowPages && Note is { IsChecklist: false, IsTrashed: false, ShowLinkPreviews: true } && !store.IsLocked(Note) ? Link() : null;
        // An address on a line of its own says nothing its preview doesn't.
        if (url != null) body = string.Join('\n', body.ReplaceLineEndings("\n").Split('\n').Where(l => l.Trim() is var t && t != url && "https://" + t != url));
        Title = Note.Title.Trim().Length > 0 ? Line(Note.Title) : body.Trim().Length > 0 ? Line(body.TrimStart().Split('\n')[0]) : url != null ? Host(url) : Note.Photos.Count > 0 ? (Note.Photos.Count == 1 ? "Photo" : $"{Note.Photos.Count} photos") : Note.IsChecklist ? "New checklist" : "New note";
        var lines = body.ReplaceLineEndings("\n").Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0);
        Preview = Note.IsChecklist ? "" : string.Join('\n', Note.Title.Trim().Length > 0 ? lines : lines.Skip(1));
        When = Note.IsTrashed && Note.TrashedAt is { } at ? "Deleted " + Times.Relative(at) : Times.Relative(Note.UpdatedAt);
        When = char.ToUpper(When[0]) + When[1..];

        // What's left to do comes first, as on Android.
        var written = items.Where(i => i.Text.Trim().Length > 0).ToList();
        var ticked = written.Count(i => i.Checked);
        HasItems = Note.IsChecklist && written.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        DoneShare = written.Count > 0 ? (double)ticked / written.Count : 0;
        Done = written.Count > 0 && ticked == written.Count ? "Done!" : $"{ticked}/{written.Count}";
        _left = Note.IsChecklist ? Line(body) : "";
        _count = HasItems == Visibility.Visible ? $"{ticked} of {written.Count} done" : "";
        var shown = written.Where(i => !i.Checked).Concat(written.Where(i => i.Checked)).Take(Look.Items).Select(i => (Line(i.Text), i.Checked, i.Indent, i is { Checked: false, Due: { } d } ? Times.Due(d) : "", i is { Checked: false, Due: { } l } && Times.DaysUntil(l) < 0)).ToList();
        if (!shown.SequenceEqual(_items)) { _items = shown; Items = [.. shown.Select(i => new RowItem(i.Item1, i.Checked, i.Indent, i.Item4, i.Item5))]; }

        var labels = Note.LabelIds.Select(store.LabelById).OfType<Label>().Select(l => LabelChip.Of(l, dark)).ToList();
        if (!labels.SequenceEqual(_labels) || _most != Look.Labels) { (_labels, _most) = (labels, Look.Labels); Labels = labels.Count > _most ? [labels[0], LabelChip.More(labels.Count - 1, dark)] : [.. labels]; }
        (_darkPage, _bare, var none) = (dark, url != null && body.Trim().Length == 0 && Note.Photos.Count == 0, url == null);
        ShowPage(url, dark);
        HasText = none && Note.Photos.Count > 0 && Note.Title.Trim().Length == 0 && body.Trim().Length == 0 && written.Count == 0 && labels.Count == 0 && !Note.IsTrashed && Note.ReminderAt == null ? Visibility.Collapsed : Visibility.Visible;
        HasPreview = Preview.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        Reminder = Note is { IsTrashed: false, ReminderAt: { } when } ? Times.Reminder(when) : "";
        var late = Note.ReminderAt < NoteStore.Now;
        (HasReminder, HasLateReminder) = (Reminder.Length > 0 && !late ? Visibility.Visible : Visibility.Collapsed, Reminder.Length > 0 && late ? Visibility.Visible : Visibility.Collapsed);
        Pinned = Note.IsPinned ? Visibility.Visible : Visibility.Collapsed;
        Fill = Palette.Brush(Note.Color, dark) ?? Palette.Theme("CardBrush", dark);
        PropertyChanged?.Invoke(this, new(null));
    }
}

internal static class Times
{
    public static int DaysUntil(DateOnly day) => day.DayNumber - DateOnly.FromDateTime(DateTime.Now).DayNumber;

    /// <summary>"Today", "Friday" or "3 Dec".</summary>
    public static string Due(DateOnly day) => DaysUntil(day) switch { 0 => "Today", 1 => "Tomorrow", -1 => "Yesterday", >= 2 and <= 6 => day.ToString("dddd"), _ => day.ToString("d MMM") };

    /// <summary>The same inside a sentence, where "today" has a small letter.</summary>
    public static string DueInLine(DateOnly day) => DaysUntil(day) is >= -1 and <= 1 ? Due(day).ToLower() : Due(day);

    public static DateTime Here(long ms) => DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(ms, 0, 253_402_300_799_999)).LocalDateTime;

    /// <summary>"Tomorrow, 09:00". The same as reminderLabel on Android.</summary>
    public static string Reminder(long ms) => $"{ReminderDay(ms)}, {Here(ms):t}";
    public static string ReminderDay(long ms)
    {
        var at = Here(ms);
        return DaysUntil(DateOnly.FromDateTime(at)) switch { 0 => "Today", 1 => "Tomorrow", -1 => "Yesterday", >= 2 and <= 5 => $"{at:ddd}", _ => at.Year == DateTime.Now.Year ? $"{at:MMM d}" : $"{at:MMM d, yyyy}" };
    }

    /// <summary>"tomorrow at 09:00", inside a sentence.</summary>
    public static string ReminderInLine(long ms)
    {
        var day = ReminderDay(ms);
        return (DaysUntil(DateOnly.FromDateTime(Here(ms))) is >= -1 and <= 1 ? day.ToLower() : day) + $" at {Here(ms):t}";
    }

    /// <summary>The same as greeting() on Android.</summary>
    public static string Greeting => DateTime.Now.Hour switch { >= 5 and <= 11 => "Good morning", >= 12 and <= 16 => "Good afternoon", >= 17 and <= 21 => "Good evening", _ => "Late night thoughts" };

    /// <summary>The same wording as relativeTime on Android.</summary>
    public static string Relative(long ms)
    {
        var time = DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(ms, 0, 253_402_300_799_999)).LocalDateTime; var now = DateTime.Now; var ago = now - time;
        return ago < TimeSpan.FromMinutes(1) ? "just now"
            : ago < TimeSpan.FromHours(1) ? $"{(int)ago.TotalMinutes} min ago"
            : time.Date == now.Date ? $"today at {time:t}"
            : time.Date == now.Date.AddDays(-1) ? $"yesterday at {time:t}"
            : ago < TimeSpan.FromDays(6) ? $"{time:dddd}"
            : time.Year == now.Year ? $"{time:MMM d}" : $"{time:MMM d, yyyy}";
    }
}
