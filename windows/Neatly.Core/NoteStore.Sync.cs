using System.Text.Json.Nodes;
using Neatly.Core.Sync;

namespace Neatly.Core;

/// <summary>What <see cref="Syncer"/> needs from the store: to put in notes from other devices exactly as they are.</summary>
public sealed partial class NoteStore
{
    /// <summary>Puts memory back if the transaction these belong to fails.</summary>
    private readonly List<Action> _undo = [];

    internal IReadOnlyDictionary<string, (string Kind, long At)> Deletions => _deleted;
    internal Note? Find(string id) => _notes.GetValueOrDefault(id);
    /// <summary>Written to disk, whether or not it could be read back.</summary>
    internal bool IsStored(string id) => _stored.Contains(id);
    internal void Together(Action work) => InTransaction(work);

    // ---- Sync's own records, sealed like everything else ----------------------------------------

    internal IEnumerable<(string Id, JsonObject Json)> LoadSync(string kind)
    {
        using var all = Command("SELECT id, data FROM items WHERE kind=$kind", ("$kind", "sync-" + kind));
        using var r = all.ExecuteReader();
        while (r.Read()) yield return (r.GetString(0), Unseal((byte[])r[1], $"sync-{kind}/{r.GetString(0)}"));
    }

    internal void PutSync(string kind, string id, JsonObject json) => Put("sync-" + kind, id, json);
    internal void RemoveSync(string kind, string id) => Run("DELETE FROM items WHERE kind=$kind AND id=$id", ("$kind", "sync-" + kind), ("$id", id));
    internal void ForgetSync() => Run("DELETE FROM items WHERE kind LIKE 'sync-%'");

    // ---- Notes --------------------------------------------------------------------------------

    internal static LocalNote Local(Note n) => new()
    {
        Title = n.Title, Text = n.Content, IsChecklist = n.IsChecklist, Color = n.Color, Pinned = n.IsPinned, PinOrder = n.PinOrder, Archived = n.IsArchived,
        Items = !n.IsChecklist ? [] : [.. n.Items.Select(i => new LocalItem(i.Id, i.Text, i.Checked, i.Indent, Note.Long(i.Json, "due")))],
        Trashed = n.IsTrashed, TrashedAt = n.TrashedAt, ReminderAt = n.ReminderAt, Repeat = Note.Str(n.Json, "repeat") is { Length: > 0 } r ? r : "none",
        ShowLinkPreviews = !n.Json.ContainsKey("showLinkPreviews") || Note.Bool(n.Json, "showLinkPreviews"),
        Labels = n.LabelIds, Photos = n.Photos, CreatedAt = n.CreatedAt, UpdatedAt = n.UpdatedAt, ChangedAt = n.ChangedAt,
    };

    /// <summary>Makes a note exactly like <paramref name="now"/>, adding it if it isn't here.</summary>
    internal Note ApplySynced(string id, LocalNote now)
    {
        if (_notes.TryGetValue(id, out var note))
        {
            var (before, dirty) = ((JsonObject)note.Json.DeepClone(), note.Dirty);
            _undo.Add(() => { note.Replace(before); note.Dirty = dirty; });
        }
        else
        {
            _notes[id] = note = new Note(new JsonObject { ["syncId"] = id });
            _undo.Add(() => { _notes.Remove(id); _stored.Remove(id); });
            ForgetDeletion(id);
        }
        var json = (JsonObject)note.Json.DeepClone();
        var items = note.Items.GroupBy(i => i.Id).ToDictionary(g => g.Key, g => g.First().Json);
        json["title"] = now.Title; json["content"] = now.Text; json["isChecklist"] = now.IsChecklist; json["color"] = now.Color;
        json["pinned"] = now.Pinned; json["pinOrder"] = now.PinOrder; json["archived"] = now.Archived; json["trashed"] = now.Trashed; json["trashedAt"] = now.TrashedAt;
        json["reminderAt"] = now.ReminderAt; json["repeat"] = now.Repeat; json["showLinkPreviews"] = now.ShowLinkPreviews;
        json["createdAt"] = now.CreatedAt; json["updatedAt"] = now.UpdatedAt; json["changedAt"] = Math.Max(note.ChangedAt, now.ChangedAt);
        json["labels"] = new JsonArray([.. now.Labels.Select(l => (JsonNode)l)]);
        if (now.Photos.Count > 0) json["photos"] = new JsonArray([.. now.Photos.Select(p => (JsonNode)p)]); else json.Remove("photos");
        json["items"] = new JsonArray([.. now.Items.Select(i => ItemJson(i, items.GetValueOrDefault(i.Id)))]);
        note.Replace(json);
        Put(NoteKind, id, json);
        _stored.Add(id);
        note.Dirty = false;
        return note;
    }

    private static JsonNode ItemJson(LocalItem i, JsonObject? was)
    {
        var o = (JsonObject?)was?.DeepClone() ?? [];
        o["id"] = i.Id; o["text"] = i.Text; o["checked"] = i.Checked;
        if (i.Indent > 0) o["indent"] = i.Indent; else o.Remove("indent");
        if (i.Due != null) o["due"] = i.Due; else o.Remove("due");
        return o;
    }

    internal void RemoveSynced(Note note, long at)
    {
        Run("DELETE FROM items WHERE kind='note' AND id=$id", ("$id", note.Id));
        Run("DELETE FROM versions WHERE note=$id", ("$id", note.Id));
        _undo.Add(() => { _notes[note.Id] = note; _stored.Add(note.Id); });
        _notes.Remove(note.Id); _stored.Remove(note.Id);
        KeepDeletion(note.Id, NoteKind, at);
    }

    private void KeepDeletion(string id, string kind, long at)
    {
        _undo.Add(() => _deleted.Remove(id));
        _deleted[id] = (kind, at);
        Put(DeletedKind, id, new JsonObject { ["kind"] = kind, ["deletedAt"] = at });
    }

    private void ForgetDeletion(string id)
    {
        if (!_deleted.Remove(id, out var was)) return;
        _undo.Add(() => _deleted[id] = was);
        Run("DELETE FROM items WHERE kind='deleted' AND id=$id", ("$id", id));
    }

    // ---- Labels -------------------------------------------------------------------------------

    internal static LocalLabel Local(Label l) => new(l.Name, l.Color, l.Icon, Note.Long(l.Json, "createdAt") ?? 0, Note.Long(l.Json, "changedAt") ?? 0);

    internal Label ApplySyncedLabel(string id, LocalLabel now)
    {
        var was = _labels.GetValueOrDefault(id);
        var json = (JsonObject?)was?.Json.DeepClone() ?? new JsonObject { ["syncId"] = id };
        json["name"] = now.Name; json["createdAt"] = now.CreatedAt; json["changedAt"] = Math.Max(now.ChangedAt, Note.Long(json, "changedAt") ?? 0);
        if (now.Color != null) json["color"] = now.Color;
        if (now.Icon != null) json["icon"] = now.Icon;
        _undo.Add(() => { if (was != null) _labels[id] = was; else _labels.Remove(id); });
        if (was == null) ForgetDeletion(id);
        Put(LabelKind, id, json);
        return _labels[id] = new(json);
    }

    internal void RemoveSyncedLabel(Label label, long at)
    {
        Run("DELETE FROM items WHERE kind='label' AND id=$id", ("$id", label.Id));
        _undo.Add(() => _labels[label.Id] = label);
        _labels.Remove(label.Id);
        KeepDeletion(label.Id, LabelKind, at);
    }

    // ---- Version history ------------------------------------------------------------------------

    /// <summary>Keeps text another device changed at the same time. <paramref name="from"/> is where it was written. False if it's already there.</summary>
    internal bool AddConflict(string id, Content c, string from)
    {
        var version = new NoteVersion(new JsonObject
        {
            ["title"] = c.Title, ["content"] = c.Text, ["isChecklist"] = c.IsChecklist, ["savedAt"] = Now, ["conflict"] = true, ["from"] = from,
            ["items"] = new JsonArray([.. c.Items.Select(i => (Id: i, X: c.AllItems[i])).Select(i => ItemJson(new(i.Id, i.X.Text("text"), i.X.Flag("checked"), i.X.Number("indent") > 0 ? 1 : 0, i.X.Number("due")), null))]),
        });
        if (!_notes.TryGetValue(id, out var note) || Versions(note).Any(v => v.SameTextAs(version))) return false;
        AddVersion(id, version);
        return true;
    }

    /// <summary>
    /// Keeps what a note says before another device's newer text replaces it, but not on every sync while
    /// someone types there. Text written here at <paramref name="writtenHere"/> is always kept once.
    /// </summary>
    internal void AddVersionBeforeSync(Note note, long writtenHere)
    {
        var all = Versions(note);
        if (all.FirstOrDefault(v => !v.IsConflict) is { } last && last.SavedAt > Now - 10 * 60_000 && last.SavedAt > writtenHere) return;
        var version = NoteVersion.Of(note);
        if (!all.Any(v => v.SameTextAs(version))) AddVersion(note.Id, version);
    }

    internal void MoveVersions(Note from, Note to)
    {
        var there = Versions(to);
        foreach (var v in Versions(from).Reverse()) if (!there.Any(t => t.SameTextAs(v))) AddVersion(to.Id, v);
    }
}
