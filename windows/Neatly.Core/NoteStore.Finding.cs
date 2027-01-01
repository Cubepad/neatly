using System.Text.Json.Nodes;

namespace Neatly.Core;

/// <summary>Searching, links between notes, changing several notes at once, and templates.</summary>
public sealed partial class NoteStore
{
    public const int MaxTemplates = 40;
    private const string TemplateKind = "template";

    // ---- Searching and links -----------------------------------------------------------------

    /// <summary>What a search finds, best first: notes with it in their title, then the last edited. Nothing if there's nothing to look for.</summary>
    public List<Note> Find(string query, SearchFilters filters)
    {
        var q = query.Trim();
        if (q.Length == 0 && !filters.IsActive) return [];
        return [.. Notes.Where(n => filters.Allow(n) && Matches(n, q)).OrderByDescending(n => q.Length > 0 && n.Title.Contains(q, StringComparison.OrdinalIgnoreCase)).ThenByDescending(n => n.UpdatedAt)];
    }

    private static bool Same(string a, string b) => a.Trim().Equals(b.Trim(), StringComparison.OrdinalIgnoreCase);

    /// <summary>The note a link with this title leads to.</summary>
    public Note? NoteTitled(string title) => title.Trim().Length == 0 ? null : Notes.Where(n => !n.IsTrashed && Same(n.Title, title)).MaxBy(n => n.UpdatedAt);

    /// <summary>Notes with a link to this one, the last edited first.</summary>
    public List<Note> LinkedFrom(Note note)
    {
        if (note.Title.Trim().Length == 0) return [];
        bool Links(string text) => text.Contains("[[", StringComparison.Ordinal) && NoteLinks.In(text).Any(l => Same(l, note.Title));
        return [.. Notes.Where(n => n != note && !n.IsTrashed && (Links(n.Content) || n.Items.Any(i => Links(i.Text)))).OrderByDescending(n => n.UpdatedAt)];
    }

    /// <summary>Notes a link could lead to: those whose title starts with what's typed, then those with it anywhere in the title.</summary>
    public List<Note> Linkable(Note from, string typed, int most)
    {
        var q = typed.Trim();
        return [.. Notes.Where(n => n != from && !n.IsTrashed && NoteLinks.Fits(n.Title) && n.Title.Contains(q, StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(n => n.Title.TrimStart().StartsWith(q, StringComparison.OrdinalIgnoreCase)).ThenByDescending(n => n.UpdatedAt).DistinctBy(n => n.Title.Trim().ToUpperInvariant()).Take(most)];
    }

    // ---- Several notes -----------------------------------------------------------------------

    /// <summary>Where a note was before it was moved, so that can be undone.</summary>
    public readonly record struct Place(Note Note, bool Pinned, long PinOrder, bool Archived, long? TrashedAt);

    public static List<Place> Places(IEnumerable<Note> notes) => [.. notes.Select(n => new Place(n, n.IsPinned, n.PinOrder, n.IsArchived, n.IsTrashed ? n.TrashedAt ?? Now : null))];

    private bool IsHere(Note n) => _notes.GetValueOrDefault(n.Id) == n;

    /// <summary>Puts notes back where they were, except any that have been deleted for good since.</summary>
    public void PutBack(IEnumerable<Place> places) => InTransaction(() =>
    {
        foreach (var p in places.Where(p => IsHere(p.Note)).ToList())
            Change([p.Note], n => (n.IsTrashed, n.TrashedAt, n.IsArchived, n.IsPinned, n.PinOrder) = (p.TrashedAt != null, p.TrashedAt, p.Archived, p.Pinned, p.PinOrder));
    });

    public void SetPinned(IEnumerable<Note> notes, bool pinned) => InTransaction(() => { foreach (var n in notes.ToList()) SetPinned(n, pinned); });
    public void SetColor(IEnumerable<Note> notes, string color) => Change(notes, n => n.Color = color);
    public void SetArchived(IEnumerable<Note> notes, bool archived) => InTransaction(() => { foreach (var n in notes.ToList()) SetArchived(n, archived); });
    public void Trash(IEnumerable<Note> notes) => InTransaction(() => { foreach (var n in notes.ToList()) Trash(n); });
    public void Untrash(IEnumerable<Note> notes) => InTransaction(() => { foreach (var n in notes.ToList()) Untrash(n); });
    public void SetLabel(IEnumerable<Note> notes, string labelId, bool on) => InTransaction(() => { foreach (var n in notes.ToList()) if (n.LabelIds.Contains(labelId) != on) SetLabel(n, labelId, on); });

    /// <summary>
    /// One new note with everything in these, oldest first, which then go to the trash. Checklists stay a checklist; anything
    /// else becomes text with a heading for each note. The same rules as mergeNotes on Android. Also says how many photos couldn't be copied.
    /// </summary>
    public (Note Note, int PhotosMissed) Merge(IEnumerable<Note> notes)
    {
        var all = notes.OrderBy(n => n.CreatedAt).ToList();
        var merged = Merged(all);
        var photos = all.SelectMany(n => n.Photos).Distinct().ToList();
        var copies = photos.Select(Photos.Copy).OfType<string>().ToList(); // Each photo belongs to one note.
        if (copies.Count > 0) merged.SetPhotos(copies);
        _notes[merged.Id] = merged;
        try { InTransaction(() => { Save(merged); Trash(all); }); }
        catch { _notes.Remove(merged.Id); throw; }
        return (merged, photos.Count - copies.Count);
    }

    internal static Note Merged(IReadOnlyList<Note> ordered)
    {
        var lists = ordered.All(n => n.IsChecklist);
        var title = ordered.Select(n => n.Title.Trim()).FirstOrDefault(t => t.Length > 0) ?? "";
        IEnumerable<ChecklistItem> Written(Note n) => n.Items.Where(i => !string.IsNullOrWhiteSpace(i.Text));
        var parts = ordered.Select((n, i) =>
        {
            var heading = n.Title.Trim() is { Length: > 0 } t && !(i == 0 && t == title) ? "## " + t : "";
            var text = n.IsChecklist ? string.Join('\n', Written(n).Select(x => "- " + x.Text)) : n.Content.Trim();
            return string.Join('\n', ((string[])[heading, text]).Where(s => !string.IsNullOrWhiteSpace(s)));
        }).Where(s => s.Length > 0);
        var ids = new HashSet<string>();
        var items = !lists ? [] : ordered.SelectMany(Written).Select(i =>
        {
            var json = (JsonObject)i.Json.DeepClone();
            if (!ids.Add(i.Id)) json["id"] = Guid.NewGuid().ToString(); // A list and its duplicate have items with the same ids. They're still different items.
            return json;
        });
        var merged = new Note(NewNote(lists, ordered.SelectMany(n => n.LabelIds).Distinct()))
        {
            Title = title, Content = lists ? "" : string.Join("\n\n", parts), Color = ordered[0].Color, IsPinned = ordered.Any(n => n.IsPinned), PinOrder = ordered.Max(n => n.PinOrder), Dirty = true,
        };
        merged.Json["items"] = new JsonArray([.. items]);
        return merged;
    }

    /// <summary>Undoes a merge.</summary>
    public void Unmerge(Note merged, IEnumerable<Place> places) => InTransaction(() =>
    {
        PutBack(places);
        if (IsHere(merged)) DeleteForever([merged]);
    });

    // ---- Templates ---------------------------------------------------------------------------

    private readonly Dictionary<string, JsonObject> _templates = [];

    /// <summary>Your own templates, newest first.</summary>
    public IReadOnlyList<Template> Templates => [.. _templates.OrderByDescending(t => Note.Long(t.Value, "createdAt") ?? 0).Select(t => new Template(t.Key, Note.Str(t.Value, "name"), BlurbOf(t.Value), () => t.Value))];

    private static string BlurbOf(JsonObject t) => Note.Bool(t, "isChecklist")
        ? new Note(t).Items.Count(i => !string.IsNullOrWhiteSpace(i.Text)) is 1 ? "1 item" : $"{new Note(t).Items.Count(i => !string.IsNullOrWhiteSpace(i.Text))} items"
        : Note.Str(t, "title").Trim() is { Length: > 0 } title ? title : "Your template";

    /// <summary>Keeps a note's text, list, colour and labels to start new ones from. Not its ticks, photos, reminder or pin. Null if there are already too many.</summary>
    public Template? SaveTemplate(Note note, string name)
    {
        if (_templates.Count >= MaxTemplates) return null;
        var items = (JsonArray?)note.Json["items"]?.DeepClone() ?? [];
        foreach (var i in items.OfType<JsonObject>()) { i["checked"] = false; i.Remove("due"); }
        var json = new JsonObject
        {
            ["name"] = name.Trim() is { Length: > 0 } n ? n[..Math.Min(n.Length, 80)] : "My template", ["createdAt"] = Math.Max(Now, _templates.Values.Select(t => Note.Long(t, "createdAt") ?? 0).DefaultIfEmpty().Max() + 1),
            ["title"] = note.Title, ["content"] = note.Content, ["isChecklist"] = note.IsChecklist, ["items"] = items, ["color"] = note.Color, ["labels"] = note.Json["labels"]?.DeepClone(),
        };
        var id = Guid.NewGuid().ToString();
        PutTemplate(id, json);
        return Templates.First(t => t.Id == id);
    }

    private void PutTemplate(string id, JsonObject json) { Put(TemplateKind, id, json); _templates[id] = json; }

    /// <summary>Deletes one of your templates. Returns what puts it back.</summary>
    public Action DeleteTemplate(Template template)
    {
        var (id, json) = (template.Id!, _templates[template.Id!]);
        Run("DELETE FROM items WHERE kind='template' AND id=$id", ("$id", id));
        _templates.Remove(id);
        return () => PutTemplate(id, json);
    }

    /// <summary>A new note that starts as the template. It's only kept once it's been saved or left.</summary>
    public Note Create(Template template, string? labelId = null)
    {
        var from = template.Json;
        var labels = new Note(from).LabelIds.Where(_labels.ContainsKey).Concat(labelId != null ? [labelId] : []).Distinct();
        var note = new Note(NewNote(template.IsChecklist, labels)) { Title = Note.Str(from, "title"), Content = Note.Str(from, "content"), Color = template.Color, Dirty = true };
        foreach (var i in (from["items"] as JsonArray ?? []).OfType<JsonObject>()) note.InsertItem(note.Items.Count, (int)(Note.Long(i, "indent") ?? 0)).Text = Note.Str(i, "text");
        if (note is { IsChecklist: true, Items.Count: 0 }) note.InsertItem(0);
        return _notes[note.Id] = note;
    }
}
