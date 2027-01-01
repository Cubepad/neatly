using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Neatly.Core;
using Windows.System;
using Windows.UI.Core;

namespace NeatlyApp;

/// <summary>
/// Selecting several notes, to do something to all of them. Ctrl+click or Shift+click starts it, as does Select in a card's menu.
/// The picks are kept here and not by the list, because the list only holds the cards you've scrolled to.
/// </summary>
public sealed partial class MainWindow
{
    private readonly HashSet<Note> _picks = [];
    private Note? _anchor; // Where Shift+click counts from.
    private bool? _barForTrash;

    internal bool Picking => _picks.Count > 0;
    /// <summary>The selected notes, in the list's order.</summary>
    internal List<Note> Picks => [.. _shown.Where(r => _picks.Contains(r.Note)).Select(r => r.Note)];

    /// <summary>A click with Ctrl or Shift held adds to what's selected, which starts as the open note.</summary>
    internal void PickWith(Note note, bool range)
    {
        if (_section == Section.Locked && !Searching) { Open(note); return; } // What can be done to several notes isn't for locked ones.
        if (!Picking && !Settle(note)) return;
        if (!Picking && _settings.NoteBeside && _note != null && _shown.Any(r => r.Note == _note)) { _picks.Add(_note); _anchor = _note; }
        if (range && _anchor != null) PickTo(note);
        else if (note != _note || _picks.Count != 1) Toggle(note);
        ShowPicks();
    }

    internal void StartPicking(Note note)
    {
        if (Picking || Store.IsLocked(note) || !Settle(note)) return;
        _picks.Add(note); _anchor = note;
        ShowPicks();
    }

    /// <summary>Saves what's being typed. An empty note goes, as it does whenever it's left, so that one can't be picked.</summary>
    private bool Settle(Note? picked)
    {
        SaveNow();
        if (_note is not { IsBlank: true } blank) return true;
        Shut(); Refresh();
        return picked != blank;
    }

    private void Toggle(Note note) { if (!_picks.Remove(note)) _picks.Add(note); _anchor = note; }

    private void PickTo(Note note)
    {
        int from = _shown.FindIndex(r => r.Note == _anchor), to = _shown.FindIndex(r => r.Note == note);
        if (to < 0) return;
        if (from < 0) { Toggle(note); return; }
        for (var i = Math.Min(from, to); i <= Math.Max(from, to); i++) _picks.Add(_shown[i].Note);
    }

    internal void PickAll()
    {
        if (_section == Section.Locked && !Searching) return;
        if (!Picking) Settle(null);
        foreach (var row in _shown) _picks.Add(row.Note);
        if (Picking) ShowPicks();
    }

    internal void StopPicking()
    {
        if (!Picking) return;
        _picks.Clear(); _anchor = null;
        ShowPicks();
    }

    private bool _showedPicks;
    /// <summary>Brings the cards, the heading and the buttons in line with what's selected.</summary>
    private void ShowPicks()
    {
        if (Picking != _showedPicks)
        {
            _showedPicks = Picking;
            UseList();
            if (TypesRow.ActualHeight > 0) PickBar.Height = TypesRow.ActualHeight; // So the cards below stay where they are.
            NewButton.Visibility = TypesRow.Visibility = Picking ? Visibility.Collapsed : Visibility.Visible;
            PickHead.Visibility = PickBar.Visibility = Picking ? Visibility.Visible : Visibility.Collapsed;
            if (Picking) Motion.Enter(PickBar, 8);
            Refresh();
        }
        else foreach (var row in _cards.OfType<NoteRow>()) row.Mark(Picking, _picks.Contains(row.Note));
        if (!Picking) return;
        SectionTitle.Text = $"{_picks.Count} selected";
        SectionNote.Text = "Click notes to add or remove them";
        var trash = _picks.All(n => n.IsTrashed);
        if (trash != _barForTrash) { _barForTrash = trash; BuildPickBar(trash); }
        foreach (var (button, glyph, name, on) in _pickTools) { var (g, n) = (glyph(), name()); ((FontIcon)button.Content).Glyph = g; ToolTipService.SetToolTip(button, n); AutomationProperties.SetName(button, n); button.IsEnabled = on(); }
    }

    private readonly List<(Button, Func<string> Glyph, Func<string> Name, Func<bool> On)> _pickTools = [];

    private void BuildPickBar(bool trash)
    {
        PickBar.Children.Clear(); _pickTools.Clear();
        void Add(Func<string> glyph, Func<string> name, Action? action, Func<UIElement>? inside = null, Func<bool>? on = null)
        {
            var b = new Button { Content = new FontIcon(), Width = 38, Height = 32, Padding = new(0), Style = (Style)Application.Current.Resources["SubtleButtonStyle"] };
            if (action != null) b.Click += (_, _) => action();
            if (inside != null)
            {
                var flyout = new Flyout { Placement = Microsoft.UI.Xaml.Controls.Primitives.FlyoutPlacementMode.Bottom };
                flyout.Opening += (_, _) => flyout.Content = inside();
                _pickFlyout = b.Flyout = flyout;
            }
            _pickTools.Add((b, glyph, name, on ?? (() => true)));
            PickBar.Children.Add(b);
        }
        if (trash)
        {
            Add(() => "\uE7A7", () => "Restore", UntrashPicks);
            Add(() => "\uE74D", () => "Delete forever", () => _ = DeletePicks());
            return;
        }
        Add(() => AllPinned ? "\uE77A" : "\uE718", () => AllPinned ? "Unpin" : "Pin", PinPicks);
        Add(() => "\uE790", () => "Colour", null, () => Dots(k => _picks.All(n => n.Color == k), ColourPicks));
        Add(() => "\uE8EC", () => "Labels", null, () => LabelTicks(Picks, ChangePicks));
        Add(() => "\uE7B8", () => AllArchived ? "Unarchive" : "Archive", ArchivePicks);
        Add(() => "\uE8C8", () => "Duplicate", DuplicatePicks);
        Add(() => "\uEA3C", () => "Merge into one note", MergePicks, on: () => _picks.Count > 1);
        Add(() => "\uE74D", () => "Move to trash (Del)", TrashPicks);
    }

    private Microsoft.UI.Xaml.Controls.Primitives.FlyoutBase? _pickFlyout;
    private bool AllPinned => _picks.All(n => n.IsPinned);
    private bool AllArchived => _picks.All(n => n.IsArchived);
    private static string Count(int n) => n == 1 ? "Note" : $"{n} notes";

    /// <summary>Changes the selected notes, then updates everything on screen that shows them.</summary>
    private bool ChangePicks(Action change)
    {
        SaveNow();
        if (!Try(change)) return false;
        if (_note is { } open) Follow(open); else Refresh();
        ShowPicks();
        return true;
    }

    /// <summary>The same for the last thing done to them, after which nothing is selected. Returns what they were, or null if it failed.</summary>
    private List<Note>? Finish(Action<List<Note>> change)
    {
        var notes = Picks;
        if (!ChangePicks(() => change(notes))) return null;
        StopPicking();
        return notes;
    }

    internal void PinPicks() { var pin = !AllPinned; Finish(n => Store.SetPinned(n, pin)); }
    internal void ColourPicks(string colour) { _pickFlyout?.Hide(); Finish(n => Store.SetColor(n, colour)); }

    internal void ArchivePicks()
    {
        var (archive, was, open) = (!AllArchived, NoteStore.Places(Picks), _note);
        if (Finish(n => Store.SetArchived(n, archive)) is { } n) Say($"{Count(n.Count)} {(archive ? "archived" : "unarchived")}", () => PutBack(was, open));
    }

    internal void TrashPicks()
    {
        var (was, open) = (NoteStore.Places(Picks), _note);
        if (Finish(Store.Trash) is { } n) Say($"{Count(n.Count)} moved to trash", () => PutBack(was, open));
    }

    internal void UntrashPicks() { if (Finish(Store.Untrash) is { } n) Say($"{Count(n.Count)} restored"); }

    private void DuplicatePicks()
    {
        if (Finish(notes => { foreach (var n in notes) Store.Duplicate(n); }) is { } n) Say($"{Count(n.Count)} duplicated");
    }

    private async Task DeletePicks()
    {
        var notes = Picks;
        if (!await Ask(notes.Count == 1 ? "Delete this note forever?" : $"Delete {notes.Count} notes forever?", "You can't undo this.", "Delete")) return;
        RemovePicks(notes);
    }

    internal void RemovePicks(List<Note> notes)
    {
        var at = Math.Max(0, _shown.FindIndex(r => r.Note == _note));
        if (!Try(() => Store.DeleteForever(notes))) return;
        StopPicking();
        var open = _note != null && notes.Contains(_note);
        if (open) Shut();
        Refresh();
        if (open) OpenAt(at);
    }

    internal void MergePicks()
    {
        var (notes, reading) = (Picks, _settings.NoteBeside);
        SaveNow();
        var was = NoteStore.Places(notes);
        if (notes.Count < 2 || _note != null && notes.Contains(_note) && !Leave()) return;
        (Note Note, int Missed) merged = default;
        var done = Try(() => merged = Store.Merge(notes));
        StopPicking();
        Refresh();
        if (!done) { if (_note == null) OpenAt(0); return; }
        if (!Belongs(merged.Note)) Reveal(merged.Note); // Made from archived notes, it isn't archived itself.
        else if (reading) Open(merged.Note);
        Say($"{notes.Count} notes merged." + (merged.Missed switch { 0 => "", 1 => " A photo couldn't be copied. It's still with its note in the trash.", var n => $" {n} photos couldn't be copied. They're still with their notes in the trash." }), () =>
        {
            if (!Try(() => Store.Unmerge(merged.Note, was))) return;
            if (_note == merged.Note) Shut();
            Refresh();
            if (_note == null) OpenAt(Math.Max(0, _shown.FindIndex(r => notes.Contains(r.Note))));
        });
    }

    private void PutBack(List<NoteStore.Place> places, Note? open)
    {
        if (!Try(() => Store.PutBack(places))) return;
        Refresh();
        if (open != null && _settings.NoteBeside && Store.Has(open) && Belongs(open)) Open(open);
    }

    private void OnPickAll(object sender, RoutedEventArgs e) => PickAll();
    private void OnStopPicking(object sender, RoutedEventArgs e) => StopPicking();

    /// <summary>What can be done to everything selected, when one of those cards is right-clicked.</summary>
    private void AddPickMenu(Action<string, string, Action> add, Action line)
    {
        if (_picks.All(n => n.IsTrashed)) { add("Restore", "\uE7A7", UntrashPicks); add("Delete forever", "\uE74D", () => _ = DeletePicks()); return; }
        add(AllPinned ? "Unpin" : "Pin", AllPinned ? "\uE77A" : "\uE718", PinPicks);
        add(AllArchived ? "Unarchive" : "Archive", "\uE7B8", ArchivePicks);
        add("Duplicate", "\uE8C8", DuplicatePicks);
        add("Lock", "\uE72E", () => _ = LockNotes(Picks));
        if (_picks.Count > 1) add("Merge into one note", "\uEA3C", MergePicks);
        line();
        add("Move to trash", "\uE74D", TrashPicks);
    }
}
