using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>Links between notes, written [[Its title]]: suggestions while you type one, opening them, and which notes link to this one.</summary>
public sealed partial class MainWindow
{
    private const int MostSuggestions = 6;
    private List<Note> _linkable = [];
    private int _linkAt;
    private (int Open, string Typed)? _linking, _dismissed;

    private void StartLinks()
    {
        Editor.StateChanged += ShowLinks;
        Editor.Left += HideLinks;
        Editor.First = OnLinkKey;
        Editor.LinkAsked += () => { Editor.Put(NoteLinks.Start(Editor.Value)); ShowLinks(); };
        Editor.Followed += at => FollowLink(at);
    }

    internal string LinkRows => LinkList.Visibility == Visibility.Visible ? string.Join("|", LinkStack.Children.OfType<Button>().Select(b => AutomationProperties.GetName(b))) : "";

    private void HideLinks() { LinkList.Visibility = Visibility.Collapsed; (_linking, _linkable) = (null, []); }

    /// <summary>While the cursor is in a link, offers notes to finish it with, or to open the one it leads to.</summary>
    private void ShowLinks()
    {
        if (_note is not { IsChecklist: false, IsTrashed: false } note || !Editor.IsIn) { HideLinks(); return; }
        var value = Editor.Value;
        var query = NoteLinks.QueryAt(value);
        if (query != _dismissed) _dismissed = null;
        if (query is { } q && _dismissed == null)
        {
            if (_linking != query) _linkAt = 0;
            (_linking, _linkable) = (query, Store.Linkable(note, q.Typed, MostSuggestions));
            if (_linkable.Count == 0) { LinkList.Visibility = Visibility.Collapsed; return; }
            LinkStack.Children.Clear();
            foreach (var to in _linkable) LinkStack.Children.Add(LinkRow(to.IsChecklist ? "\uE9D5" : "\uE70B", to.Title.Trim(), () => FinishLink(to)));
            MarkLink();
        }
        else if (NoteLinks.TitleAt(value) is { } link)
        {
            HideLinks();
            LinkStack.Children.Clear();
            LinkStack.Children.Add(LinkRow("\uE8A7", (Store.NoteTitled(link.Title) == null ? "Create \u201C" : "Open \u201C") + link.Title + "\u201D", () => OpenLinked(link.Title)));
        }
        else { HideLinks(); return; }
        PlaceLinks();
    }

    private Button LinkRow(string glyph, string text, Action click)
    {
        var b = new Button
        {
            Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { new FontIcon { Glyph = glyph, FontSize = 14 }, new TextBlock { Text = text, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 230 } } },
            HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left, Padding = new(10, 7, 10, 7),
            Style = (Style)Application.Current.Resources["SubtleButtonStyle"], IsTabStop = false, AllowFocusOnInteraction = false, // The cursor stays in the note.
        };
        AutomationProperties.SetName(b, text);
        b.Click += (_, _) => click();
        return b;
    }

    private void MarkLink()
    {
        foreach (var (b, i) in LinkStack.Children.OfType<Button>().Select((b, i) => (b, i)))
            if (i == _linkAt) b.Background = Themed("ChipBrush"); else b.ClearValue(Control.BackgroundProperty);
    }

    /// <summary>Just under the cursor, or above it if there's no room.</summary>
    private void PlaceLinks()
    {
        LinkList.Visibility = Visibility.Visible;
        LinkList.Measure(new(Paper.ActualWidth, double.PositiveInfinity));
        var (cursor, size) = (Editor.CursorPlace(Paper), LinkList.DesiredSize);
        var x = Math.Clamp(cursor.X - 12, 8, Math.Max(8, Paper.ActualWidth - size.Width - 10));
        var under = cursor.Bottom + 6;
        var y = under + size.Height <= Paper.ActualHeight - 8 ? under : Math.Max(8, cursor.Y - size.Height - 6);
        LinkList.Margin = new(x, y, 0, 0);
    }

    private bool OnLinkKey(VirtualKey key)
    {
        if (LinkList.Visibility == Visibility.Collapsed) return false;
        if (key == VirtualKey.Escape) { _dismissed = _linking; HideLinks(); return true; }
        if (_linking == null || _linkable.Count == 0) return false;
        switch (key)
        {
            case VirtualKey.Down: _linkAt = (_linkAt + 1) % _linkable.Count; MarkLink(); return true;
            case VirtualKey.Up: _linkAt = (_linkAt + _linkable.Count - 1) % _linkable.Count; MarkLink(); return true;
            case VirtualKey.Enter or VirtualKey.Tab: FinishLink(_linkable[Math.Min(_linkAt, _linkable.Count - 1)]); return true;
        }
        return false;
    }

    private void FinishLink(Note to)
    {
        Editor.CatchUp();
        Editor.Put(NoteLinks.Complete(Editor.Value, to.Title.Trim()));
        HideLinks();
    }

    /// <summary>Opens the link at this place in the text: a note, or a web page in the browser.</summary>
    internal bool FollowLink(int at)
    {
        var text = Editor.Value.Text;
        if (NoteLinks.TitleAt(new(text, at)) is { } link) { OpenLinked(link.Title); return true; }
        if (RichText.LinkSpans(text).FirstOrDefault(l => at >= l.Start && at <= l.End) is not { Url: { } url } || !Uri.TryCreate(url, UriKind.Absolute, out var page) || page.Scheme is not ("http" or "https")) return false;
        _ = Launcher.LaunchUriAsync(page);
        return true;
    }

    /// <summary>Opens the note with this title, or makes it if there isn't one.</summary>
    internal void OpenLinked(string title)
    {
        HideLinks();
        SaveNow();
        var from = _note;
        var to = Store.NoteTitled(title);
        if (to != null && to == from) { Say("That\u2019s this note"); return; }
        if (to == null)
        {
            if (!Leave()) return;
            title = title.Trim();
            if (!Try(() => { to = Store.Create(); to.Title = title; if (_settings.NoteColour != "default") to.Color = _settings.NoteColour; Store.Save(to); })) return;
            Say($"Created \u201C{title}\u201D");
        }
        else if (to.IsArchived) Say("Opening an archived note");
        if (Belongs(to!)) Open(to!); else Reveal(to!);
    }

    private List<(string, string)> _backLinks = [];
    /// <summary>The notes that link to the open one, under its text.</summary>
    private void ShowBackLinks(Note n)
    {
        var from = n.IsTrashed ? [] : Store.LinkedFrom(n);
        BackLinks.Visibility = from.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        var now = from.Select(f => (f.Id, Name(f))).ToList();
        if (now.SequenceEqual(_backLinks)) return;
        _backLinks = now;
        BackLinkRow.Children.Clear();
        foreach (var f in from)
        {
            var b = new Button { Content = new TextBlock { Text = Name(f), TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 200 }, Style = (Style)Root.Resources["DueChip"], Padding = new(10, 5, 10, 6) };
            b.Click += (_, _) => { if (!Store.Notes.Contains(f)) return; if (Belongs(f)) Open(f); else Reveal(f); };
            BackLinkRow.Children.Add(b);
        }
    }

    internal string LinkedFrom => BackLinks.Visibility == Visibility.Visible ? string.Join("|", _backLinks.Select(l => l.Item2)) : "";
}
