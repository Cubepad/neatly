using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Input;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>
/// Where you've been, for going back and forward. Nothing has to say where it's going: whatever changes what's shown
/// calls <see cref="Went"/>, and once that's settled the place is compared with the last one.
/// </summary>
public sealed partial class MainWindow
{
    /// <summary>A page such as Settings, or a list with perhaps a note open. <paramref name="Step"/>: reached with the arrow keys.</summary>
    private sealed record Spot(UIElement? Page, Section Section, string? Label, Note? Note, string Words, SearchFilters? Filters, SearchScope? Scope, NoteType Type, bool Step)
    {
        internal bool Searching => Words.Length > 0 || Filters != null || Scope is SearchScope.Archive or SearchScope.Trash;
        internal bool SameList(Spot o) => (Page, Section, Label, Words, Filters, Scope) == (o.Page, o.Section, o.Label, o.Words, o.Filters, o.Scope);
        internal bool Same(Spot o) => SameList(o) && Note == o.Note;
    }

    private const int MostSpots = 200;
    private readonly List<Spot> _spots = [];
    private int _spot = -1;
    private bool _going, _stepping;

    private Spot Here => _page != null ? new(_page, default, null, null, "", null, null, default, false)
        : new(null, _section, _label, _note, Search.Text.Trim(), _filters.IsActive ? _filters : null, _scope, Type, _stepping);

    internal bool CanGoBack => Nearest(-1) >= 0;
    internal bool CanGoForward => Nearest(1) >= 0;

    private void Went()
    {
        if (_going) return;
        _going = DispatcherQueue.TryEnqueue(Settled);
    }

    /// <summary>Takes in where you are now.</summary>
    private void Settled()
    {
        _going = false;
        if (_store == null) return;
        var here = Here;
        _stepping = false;
        if (_spot < 0) { _spots.Add(here); _spot = 0; }
        else if (_spots[_spot] is var was && was.Same(here)) _spots[_spot] = here with { Step = was.Step };
        else if (was.SameList(here) && here.Note == null)
        {
            // A note was closed. However that happened, Forward opens it again.
            if (_spot > 0 && _spots[_spot - 1].Same(here)) _spot--; else _spots.Insert(_spot, here);
        }
        // Each letter of a search isn't a place of its own, and nor is each note the arrow keys pass over.
        else if (here.Searching && was.Searching && !was.SameList(here) && (was.Note == null || _settings.NoteBeside) || here.Step && was.Step) _spots[_spot] = here;
        else
        {
            _spots.RemoveRange(_spot + 1, _spots.Count - _spot - 1);
            _spots.Add(here);
            if (_spots.Count > MostSpots) _spots.RemoveAt(0);
            _spot = _spots.Count - 1;
        }
        ShowArrows();
    }

    private void ShowArrows() => (BackArrow.IsEnabled, ForwardArrow.IsEnabled) = (CanGoBack, CanGoForward);

    /// <summary>The place as it is now, as the note may have moved. Null if it's gone.</summary>
    private Spot? Still(Spot s)
    {
        if (s.Label != null && Store.LabelById(s.Label) == null) return null;
        if (s.Note is not { } n) return s;
        if (!Store.Has(n)) return _settings.NoteBeside ? s with { Note = null } : null;
        if (n.IsTrashed && s.Section != Section.Trash && s.Scope != SearchScope.Trash) return _settings.NoteBeside ? s with { Note = null } : null;
        if (Store.IsLocked(n) == (s.Section == Section.Locked) && (s.Searching || s.Section switch { Section.Locked => true, Section.Archive => n.IsArchived, Section.Trash => n.IsTrashed, Section.Notes => !n.IsArchived, Section.Reminders => n.ReminderAt != null, _ => n.LabelIds.Contains(s.Label!) })) return s;
        return new(null, Home(n), null, n, "", null, null, default, false);
    }

    private Section Home(Note n) => Store.IsLocked(n) ? Section.Locked : n.IsTrashed ? Section.Trash : n.IsArchived ? Section.Archive : Section.Notes;

    /// <summary>The next place this way that's still there and isn't where you already are. -1 if there's none.</summary>
    private int Nearest(int way)
    {
        for (var i = _spot + way; i >= 0 && i < _spots.Count; i += way)
            if (Still(_spots[i]) is { } s && !s.Same(Here) && !(s.Note == null && _note != null && _settings.NoteBeside && s.SameList(Here))) return i;
        return -1;
    }

    /// <summary>Goes to where you were before. First, it closes what's on top.</summary>
    internal void Back()
    {
        if (_dialogOpen) return;
        if (Viewer.Visibility == Visibility.Visible) CloseViewer();
        else if (Picking) StopPicking();
        else Travel(-1);
    }

    internal void Forward()
    {
        if (!_dialogOpen && Viewer.Visibility == Visibility.Collapsed && !Picking) Travel(1);
    }

    private void Travel(int way)
    {
        if (_store == null) return;
        SaveNow();
        if (_note?.Dirty == true) return; // It couldn't be saved, and the window says so.
        Settled();
        var to = Nearest(way);
        if (to < 0 || Still(_spots[to]) is not { } s) return;
        Visit(s);
        _spot = Math.Min(to, _spots.Count - 1);
        _spots[_spot] = Here;
        ShowArrows();
    }

    private void Visit(Spot s)
    {
        if (s.Page != null) { ShowPage(s.Page); BuildNav(); return; }
        if (_page != null) { ShowPage(null); BuildNav(); }
        if (!s.SameList(Here))
        {
            Go(s.Section, s.Label);
            if (s.Searching) { (_filters, _scope, _words) = (s.Filters ?? new(), s.Scope, s.Words); Search.Text = s.Words; }
            Types.SelectedItem = Types.Items[(int)s.Type];
            BuildNav();
            Refresh(afresh: true);
            if (s.Note == null) { OpenFirst(); Refresh(); return; }
        }
        if (s.Note is { } n) { Open(n); if (!Reading) FocusCard(n); } else CloseNote();
    }

    private void FocusCard(Note n) { if (_rows.TryGetValue(n, out var row)) (NoteList.ContainerFromItem(row) as Microsoft.UI.Xaml.Controls.Control)?.Focus(FocusState.Programmatic); }

    private void OnBackArrow(object sender, RoutedEventArgs e) => Back();
    private void OnForwardArrow(object sender, RoutedEventArgs e) => Forward();

    /// <summary>The side buttons on a mouse.</summary>
    private void OnMouseArrows(object sender, PointerRoutedEventArgs e)
    {
        var buttons = e.GetCurrentPoint(Root).Properties;
        if (!buttons.IsXButton1Pressed && !buttons.IsXButton2Pressed) return;
        e.Handled = true;
        if (buttons.IsXButton1Pressed) Back(); else Forward();
    }
}
