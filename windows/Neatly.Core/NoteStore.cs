using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;

namespace Neatly.Core;

/// <summary>Locks the notes' key so that only this person on this PC can open it.</summary>
public interface IKeyProtector
{
    byte[] Protect(byte[] key);
    /// <summary>Throws <see cref="CryptographicException"/> if the key belongs to someone else.</summary>
    byte[] Unprotect(byte[] data);
}

/// <summary>The notes are there but can't be opened. Nothing has been changed.</summary>
public sealed class StoreException(string message, Exception? inner = null) : Exception(message, inner)
{
    /// <summary>Only because another copy of the app has them open.</summary>
    public bool InUse { get; init; }
}

/// <summary>
/// This PC's notes, in one SQLite file. Each note, label and earlier version is sealed with
/// AES-256-GCM before it's written, so the file itself only shows random ids and sizes. Notes are
/// all kept in memory while the app runs, which makes searching immediate.
///
/// Use from one thread. The file is held open exclusively, so a second copy of the app can't open it.
/// </summary>
public sealed partial class NoteStore : IDisposable
{
    public const int NormalTrashDays = 30, MaxVersions = 25;
    /// <summary>How many days a note stays in the trash before it's deleted for good.</summary>
    public int TrashDays { get; set; } = NormalTrashDays;
    private const int IvLength = 12, TagLength = 16;
    private const string NoteKind = "note", LabelKind = "label", DeletedKind = "deleted";

    private readonly SqliteConnection _db;
    private readonly byte[] _key;
    private readonly Dictionary<string, Note> _notes = [];
    private readonly Dictionary<string, Label> _labels = [];
    private readonly Dictionary<string, (string Kind, long At)> _deleted = [];
    private readonly HashSet<string> _stored = [];
    private readonly List<(Note Note, bool First)> _saving = [];
    private SqliteTransaction? _transaction;

    public PhotoStore Photos { get; }
    /// <summary>A note, label or deletion was saved here, rather than by sync.</summary>
    public event Action? Changed;

    public static long Now => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    public IReadOnlyCollection<Note> Notes => _notes.Values;
    /// <summary>Any note, even one that's locked.</summary>
    public Note? NoteById(string id) => Any(id);
    public IEnumerable<Label> Labels => _labels.Values.OrderBy(l => l.Name, StringComparer.CurrentCultureIgnoreCase);
    /// <summary>How many entries couldn't be read. They're left alone in the file.</summary>
    public int Unreadable { get; private set; }

    /// <summary>Reads pages that notes link to. What it finds is sealed with the notes' key.</summary>
    public LinkPreviews Previews(Func<byte[], Task<byte[]>> shrink, HttpMessageHandler? web = null) => new(Path.Combine(_folder, "previews"), _key, shrink, web);

    private readonly string _folder;
    public string Folder => _folder;
    private NoteStore(SqliteConnection db, byte[] key, string folder) => (_db, _key, _folder, Photos) = (db, key, folder, new(Path.Combine(folder, "photos"), key));

    // ---- Opening -----------------------------------------------------------------------------

    public static NoteStore Open(string folder, IKeyProtector protector)
    {
        Directory.CreateDirectory(folder);
        var file = Path.Combine(folder, "notes.db");
        var key = LoadKey(Path.Combine(folder, "notes.key"), File.Exists(file) && new FileInfo(file).Length > 0, protector);
        var db = new SqliteConnection(new SqliteConnectionStringBuilder { DataSource = file, Pooling = false, DefaultTimeout = 1 }.ToString());
        var store = new NoteStore(db, key, folder);
        try
        {
            db.Open();
            store.Run("PRAGMA locking_mode=EXCLUSIVE");
            store.Run("PRAGMA journal_mode=WAL");
            store.Run("PRAGMA synchronous=FULL");
            store.Run("PRAGMA secure_delete=ON"); // What's deleted is written over.
            store.Prepare();
            store.Load();
            return store;
        }
        catch (SqliteException e) when (e.SqliteErrorCode is 5 or 6)
        {
            store.Dispose();
            throw new StoreException("Neatly is already open.", e) { InUse = true };
        }
        catch (SqliteException e)
        {
            store.Dispose();
            throw new StoreException("The notes file is damaged and can't be opened.", e);
        }
        catch { store.Dispose(); throw; }
    }

    private static byte[] LoadKey(string file, bool hasNotes, IKeyProtector protector)
    {
        if (File.Exists(file))
        {
            try { if (protector.Unprotect(File.ReadAllBytes(file)) is { Length: 32 } key) return key; }
            catch (CryptographicException e) { throw new StoreException("Windows couldn't unlock your notes. They can only be opened by the Windows account that made them.", e); }
            throw new StoreException("The key to your notes is damaged.");
        }
        // Never make a new key for notes that need the old one.
        if (hasNotes) throw new StoreException("The key to your notes is missing.");
        var fresh = RandomNumberGenerator.GetBytes(32);
        var temp = file + ".tmp";
        using (var f = new FileStream(temp, FileMode.Create)) { f.Write(protector.Protect(fresh)); f.Flush(flushToDisk: true); }
        File.Move(temp, file);
        return fresh;
    }

    private void Prepare()
    {
        using var version = Command("PRAGMA user_version");
        switch ((long)version.ExecuteScalar()!)
        {
            case 0:
                InTransaction(() =>
                {
                    Run("CREATE TABLE items (kind TEXT NOT NULL, id TEXT NOT NULL, data BLOB NOT NULL, PRIMARY KEY (kind, id)) WITHOUT ROWID");
                    Run("CREATE TABLE versions (id INTEGER PRIMARY KEY, note TEXT NOT NULL, data BLOB NOT NULL)");
                    Run("CREATE INDEX versions_note ON versions (note)");
                    Put("check", "key", new JsonObject());
                    Run("PRAGMA user_version=1");
                });
                break;
            case 1: break;
            default: throw new StoreException("These notes were saved by a newer version of Neatly. Update the app to open them.");
        }
        using var check = Command("SELECT data FROM items WHERE kind='check'");
        try { Unseal((byte[])(check.ExecuteScalar() ?? throw new CryptographicException()), "check/key"); }
        catch (CryptographicException e) { throw new StoreException("The key doesn't match these notes.", e); }
    }

    private void Load()
    {
        HasVault = VaultRecord() != null;
        using var all = Command("SELECT kind, id, data FROM items WHERE kind IN ('note', 'label', 'deleted', 'reminder', 'template', 'locked')");
        using var r = all.ExecuteReader();
        while (r.Read())
        {
            var (kind, id) = (r.GetString(0), r.GetString(1));
            JsonObject json;
            try { json = Unseal((byte[])r[2], $"{kind}/{id}"); }
            catch (Exception e) when (e is CryptographicException or System.Text.Json.JsonException) { Unreadable++; _stored.Add(id); continue; }
            switch (kind)
            {
                case NoteKind: _notes[id] = new(json); _stored.Add(id); break;
                case LockedKind: _locked[id] = new(json); _stored.Add(id); break;
                case LabelKind: _labels[id] = new(json); break;
                case TemplateKind: _templates[id] = json; break;
                case ReminderKind: _waiting[id] = new(Note.Long(json, "at"), Note.Long(json, "again")); break;
                case DeletedKind: _deleted[id] = (Note.Str(json, "kind"), Note.Long(json, "deletedAt") ?? 0); break;
            }
        }
    }

    public void Dispose()
    {
        _transaction?.Dispose();
        _db.Dispose();
        CryptographicOperations.ZeroMemory(_key);
        if (_vaultKey != null) { CryptographicOperations.ZeroMemory(_vaultKey); _vaultPhotos!.Wipe(); }
    }

    // ---- Notes -------------------------------------------------------------------------------

    /// <summary>A new note. It isn't written to disk until it has something in it.</summary>
    public Note Create(bool checklist = false, string? labelId = null)
    {
        var note = new Note(NewNote(checklist, labelId != null ? [labelId] : []));
        if (checklist) note.InsertItem(0);
        return _notes[note.Id] = note;
    }

    private static JsonObject NewNote(bool checklist, IEnumerable<string> labels)
    {
        var now = Now;
        return new()
        {
            ["syncId"] = SyncId.New(), ["title"] = "", ["content"] = "", ["isChecklist"] = checklist, ["items"] = new JsonArray(), ["color"] = "default",
            ["labels"] = new JsonArray([.. labels.Select(l => (JsonNode)l)]), ["pinned"] = false, ["pinOrder"] = 0L, ["archived"] = false,
            ["trashed"] = false, ["trashedAt"] = null, ["reminderAt"] = null, ["repeat"] = "none", ["createdAt"] = now, ["updatedAt"] = now,
        };
    }

    /// <summary>Writes a note if it has changed.</summary>
    public void Save(Note note)
    {
        if (!note.Dirty || Any(note.Id) == null || (note.IsBlank && !_stored.Contains(note.Id))) return;
        note.ChangedAt = Math.Max(Now, note.ChangedAt + 1);
        if (IsLocked(note)) Put(LockedKind, note.Id, Shell(note)); else Put(NoteKind, note.Id, note.Json);
        note.Dirty = false;
        _saving.Add((note, _stored.Add(note.Id)));
        if (_transaction == null) _saving.Clear();
        Changed?.Invoke();
    }

    /// <summary>
    /// Call when leaving a note, with how it was when it was opened. Saves it and keeps the earlier
    /// text in its history, or removes it if it was left empty. Returns false if it was removed.
    /// </summary>
    public bool Close(Note note, NoteVersion opened)
    {
        if (note.IsSealed) return true; // It was saved when it was locked.
        if (Any(note.Id) == null) return false;
        if (note.IsBlank)
        {
            if (_stored.Contains(note.Id)) DeleteForever([note]);
            else { _notes.Remove(note.Id); _locked.Remove(note.Id); }
            return false;
        }
        InTransaction(() =>
        {
            if (_stored.Contains(note.Id) && !IsLocked(note) && !opened.SameTextAs(NoteVersion.Of(note))) AddVersion(note.Id, opened);
            Save(note);
        });
        return true;
    }

    /// <summary>Remembers how a note is now, for <see cref="Close"/>.</summary>
    public static NoteVersion Snapshot(Note note) => NoteVersion.Of(note);

    /// <summary>Makes the same change to several notes, all or none.</summary>
    private void Change(IEnumerable<Note> notes, Action<Note> change) => InTransaction(() => { foreach (var n in notes.ToList()) { change(n); Save(n); } });

    public void SetPinned(Note note, bool pinned) => Change([note], n => { if (pinned && !n.IsPinned) n.PinOrder = Now; n.IsPinned = pinned; if (pinned) n.IsArchived = false; });
    public void SetLinkPreviews(Note note, bool show) => Change([note], n => n.ShowLinkPreviews = show);
    public void SetColor(Note note, string color) => Change([note], n => n.Color = color);
    public void SetArchived(Note note, bool archived) => Change([note], n => { n.IsArchived = archived; if (archived) n.IsPinned = false; });
    public void Trash(Note note) => Change([note], n => { n.IsTrashed = true; n.TrashedAt = Now; n.IsPinned = false; });
    public void Untrash(Note note) => Change([note], n => { n.IsTrashed = false; n.TrashedAt = null; });
    public void SetLabel(Note note, string labelId, bool on) => Change([note], n => n.LabelIds = on ? [.. n.LabelIds, labelId] : [.. n.LabelIds.Where(l => l != labelId)]);

    public void AddPhotos(Note note, IEnumerable<string> names) => Change([note], n => n.SetPhotos([.. n.Photos, .. names]));
    public void RemovePhoto(Note note, string name) => Change([note], n => n.SetPhotos([.. n.Photos.Where(p => p != name)]));
    /// <summary>Puts a photo back where it was.</summary>
    public void PutBackPhoto(Note note, string name, int index) => Change([note], n => { if (!n.Photos.Contains(name)) n.SetPhotos([.. n.Photos.Take(index), name, .. n.Photos.Skip(index)]); });

    /// <summary>Changes the order of a note's photos. The first is its cover.</summary>
    public void ArrangePhotos(Note note, IReadOnlyList<string> names) => Change([note], n => { if (names.Order().SequenceEqual(n.Photos.Order())) n.SetPhotos([.. names]); });

    /// <summary>Deletes photos that no note has any more.</summary>
    public void CleanUpPhotos() => Photos.CleanUp(_notes.Values.SelectMany(n => n.Photos).ToHashSet());

    /// <summary>Undoes archiving or trashing, including the pin those take away.</summary>
    public void PutBack(Note note, bool pinned, bool archived) =>
        Change([note], n => { n.IsTrashed = false; n.TrashedAt = null; n.IsArchived = archived; n.IsPinned = pinned; });

    public Note Duplicate(Note note)
    {
        var json = (JsonObject)note.Json.DeepClone();
        var now = Now;
        json["syncId"] = SyncId.New();
        json["title"] = string.IsNullOrWhiteSpace(note.Title) ? "" : note.Title + " (copy)";
        json["pinned"] = false; json["reminderAt"] = null; json["createdAt"] = now; json["updatedAt"] = now;
        json.Remove("images"); json.Remove("photos"); json.Remove("changedAt");
        // Each photo belongs to one note. One that hasn't arrived yet can't be copied.
        if (note.Photos.Select(Photos.Copy).OfType<string>().ToList() is { Count: > 0 } photos) json["photos"] = new JsonArray([.. photos.Select(p => (JsonNode)p)]);
        var copy = new Note(json) { Dirty = true };
        _notes[copy.Id] = copy;
        Save(copy);
        return copy;
    }

    /// <summary>Deletes notes for good, and records that, so another device's old copy can't bring them back.</summary>
    public void DeleteForever(IEnumerable<Note> notes)
    {
        var gone = notes.ToList();
        InTransaction(() =>
        {
            foreach (var n in gone)
            {
                Run("DELETE FROM items WHERE kind IN ('note', 'locked') AND id=$id", ("$id", n.Id));
                Run("DELETE FROM versions WHERE note=$id", ("$id", n.Id));
                if (_stored.Contains(n.Id)) RecordDeleted(n.Id, NoteKind, n.ChangedAt);
            }
        });
        foreach (var n in gone) { _notes.Remove(n.Id); _locked.Remove(n.Id); _stored.Remove(n.Id); }
    }

    public void EmptyTrash() => DeleteForever(_notes.Values.Where(n => n.IsTrashed));

    /// <summary>Deletes notes that have been in the trash for <paramref name="days"/> days, or <see cref="TrashDays"/>. Returns their ids.</summary>
    public IReadOnlyList<string> PurgeTrash(int? days = null)
    {
        var before = Now - (long)TimeSpan.FromDays(days ?? TrashDays).TotalMilliseconds;
        var old = _notes.Values.Where(n => n.IsTrashed && n.TrashedAt < before).ToList();
        if (old.Count > 0) DeleteForever(old);
        return [.. old.Select(n => n.Id)];
    }

    // ---- Earlier versions --------------------------------------------------------------------

    /// <summary>Earlier versions of a note, newest first.</summary>
    public IReadOnlyList<NoteVersion> Versions(Note note)
    {
        var found = new List<NoteVersion>();
        using var all = Command("SELECT data FROM versions WHERE note=$id ORDER BY id DESC", ("$id", note.Id));
        using var r = all.ExecuteReader();
        while (r.Read())
        {
            try { found.Add(new(Unseal((byte[])r[0], "version/" + note.Id))); }
            catch (CryptographicException) { /* Damaged; the others are still good. */ }
        }
        return found;
    }

    private void AddVersion(string noteId, NoteVersion version)
    {
        if (string.IsNullOrWhiteSpace(version.Title + version.Content + string.Concat(version.ItemTexts))) return;
        Run("INSERT INTO versions (note, data) VALUES ($id, $data)", ("$id", noteId), ("$data", Seal(version.Json, "version/" + noteId)));
        TrimVersions(noteId);
    }

    /// <summary>Lets go of the oldest, but of text saved from a conflict only once there's nothing else left to let go of.</summary>
    private void TrimVersions(string noteId)
    {
        var found = new List<(long Id, bool Conflict)>();
        using (var all = Command("SELECT id, data FROM versions WHERE note=$id ORDER BY id", ("$id", noteId)))
        using (var r = all.ExecuteReader())
        {
            while (r.Read())
            {
                try { found.Add((r.GetInt64(0), new NoteVersion(Unseal((byte[])r[1], "version/" + noteId)).IsConflict)); }
                catch (CryptographicException) { found.Add((r.GetInt64(0), false)); }
            }
        }
        foreach (var (id, _) in found.OrderBy(v => v.Conflict).Take(found.Count - MaxVersions)) Run("DELETE FROM versions WHERE id=$id", ("$id", id));
    }

    // ---- Labels ------------------------------------------------------------------------------

    public Label? FindLabel(string name) => _labels.Values.FirstOrDefault(l => l.Name.Equals(name.Trim(), StringComparison.OrdinalIgnoreCase));
    public Label? LabelById(string id) => _labels.GetValueOrDefault(id);

    /// <summary>The label with this name, made if there isn't one.</summary>
    public Label AddLabel(string name, string? color = null, string? icon = null) => FindLabel(name) ?? NewLabel(name.Trim(), null, color, icon);

    private Label NewLabel(string name, string? syncId, string? color, string? icon)
    {
        var id = syncId != null && !_labels.ContainsKey(syncId) ? syncId : SyncId.New();
        var label = new Label(new JsonObject { ["syncId"] = id, ["name"] = name, ["createdAt"] = Now });
        if (color is { Length: > 0 }) label.Color = color;
        if (icon is { Length: > 0 }) label.Icon = icon;
        SaveLabel(label);
        return _labels[id] = label;
    }

    private void SaveLabel(Label label)
    {
        label.Json["changedAt"] = Math.Max(Revive(label.Id), (Note.Long(label.Json, "changedAt") ?? 0) + 1);
        Put(LabelKind, label.Id, label.Json);
        Changed?.Invoke();
    }

    /// <summary>Changes a label's name, and its colour and icon if given. False if another label already has that name.</summary>
    public bool EditLabel(Label label, string name, string? color = null, string? icon = null)
    {
        if (FindLabel(name) is { } other && other != label) return false;
        name = name.Trim();
        if (name == label.Name && (color ?? label.Color) == label.Color && (icon ?? label.Icon) == label.Icon) return true;
        label.Name = name;
        if (color != null) label.Color = color;
        if (icon != null) label.Icon = icon;
        SaveLabel(label);
        return true;
    }

    public void DeleteLabel(Label label)
    {
        InTransaction(() =>
        {
            Run("DELETE FROM items WHERE kind='label' AND id=$id", ("$id", label.Id));
            RecordDeleted(label.Id, LabelKind, Note.Long(label.Json, "changedAt") ?? 0);
            foreach (var n in _notes.Values.Where(n => n.LabelIds.Contains(label.Id)).ToList()) SetLabel(n, label.Id, false);
        });
        _labels.Remove(label.Id);
    }

    // ---- Searching ---------------------------------------------------------------------------

    /// <summary>Whether a note contains the text, in its title, body, list or label names. Same rules as Android.</summary>
    public bool Matches(Note n, string query)
    {
        var q = query.Trim();
        bool Has(string s) => s.Contains(q, StringComparison.OrdinalIgnoreCase);
        return q.Length == 0 || Has(n.Title) || Has(n.Content) || n.Items.Any(i => Has(i.Text)) || n.LabelIds.Any(l => LabelById(l) is { } label && Has(label.Name));
    }

    // ---- Backups -----------------------------------------------------------------------------

    /// <summary>
    /// Adds what a backup has and this PC doesn't, by the same rules as NotesRepository.importJson on
    /// Android. Returns how many notes were added or updated.
    /// </summary>
    public int Import(Backup backup)
    {
        var count = 0;
        var before = (_notes.ToList(), _labels.ToList(), _deleted.ToList(), _stored.ToList());
        try
        {
            InTransaction(() =>
            {
                var numbers = new Dictionary<long, string>();
                foreach (var o in (backup.Root["labels"] as JsonArray ?? []).OfType<JsonObject>())
                {
                    if (Note.Long(o, "id") is not { } number || Note.Str(o, "name") is not { Length: > 0 } name) continue;
                    var id = SyncId.Clean(Note.Str(o, "syncId"));
                    numbers[number] = ((id != null ? LabelById(id) : null) ?? FindLabel(name) ?? NewLabel(name, id, Note.Str(o, "color"), Note.Str(o, "icon"))).Id;
                }
                var known = _notes.Values.Select(n => n.Fingerprint).ToHashSet();
                foreach (var source in backup.Notes)
                {
                    if (source.IsBlank || !known.Add(source.Fingerprint)) continue; // Photo-only notes are blank here: backups have no photos.
                    var json = (JsonObject)source.Json.DeepClone();
                    json["labels"] = new JsonArray([.. Note.Str(json, "labels").Split(',').Select(s => long.TryParse(s, out var n) ? numbers.GetValueOrDefault(n) : null).OfType<string>().Distinct().Select(s => (JsonNode)s)]);
                    foreach (var key in (string[])["createdAt", "updatedAt"]) if (Note.Long(json, key) == null) json[key] = Now;
                    json.Remove("changedAt"); json.Remove("photos");
                    var id = SyncId.Clean(Note.Str(json, "syncId"));
                    if (id != null && _notes.GetValueOrDefault(id) is { } current && source.UpdatedAt > current.UpdatedAt)
                    {
                        // The same note, edited since on another device: update it and keep what it replaces in its history.
                        AddVersion(id, NoteVersion.Of(current));
                        foreach (var key in (string[])["images", "photos", "showLinkPreviews"]) if (current.Json[key] is { } kept) json[key] = kept.DeepClone();
                        json["changedAt"] = current.ChangedAt;
                    }
                    else if (id == null || _notes.ContainsKey(id) || _stored.Contains(id)) id = SyncId.New(); // An older copy of a note that's changed since: keep both.
                    json["syncId"] = id;
                    var note = new Note(json) { Dirty = true };
                    note.ChangedAt = Math.Max(note.ChangedAt, Revive(id) - 1);
                    _notes[id] = note;
                    Save(note);
                    count++;
                }
            });
        }
        catch
        {
            // The file wasn't changed, so memory mustn't be either.
            void Reset<T>(Dictionary<string, T> d, List<KeyValuePair<string, T>> old) { d.Clear(); foreach (var (k, v) in old) d[k] = v; }
            Reset(_notes, before.Item1); Reset(_labels, before.Item2); Reset(_deleted, before.Item3);
            _stored.Clear(); _stored.UnionWith(before.Item4);
            throw;
        }
        return count;
    }

    /// <summary>Every note and label as a backup, which Android can restore too.</summary>
    public Backup Export()
    {
        var numbers = Labels.Select((l, i) => (l.Id, Number: i + 1L)).ToDictionary(l => l.Id, l => l.Number);
        return new(new JsonObject
        {
            ["app"] = "neatly", ["version"] = 1, ["exportedAt"] = Now,
            ["labels"] = new JsonArray([.. Labels.Select(l =>
            {
                var json = new JsonObject { ["id"] = numbers[l.Id], ["syncId"] = l.Id, ["name"] = l.Name };
                if (l.Color != null) json["color"] = l.Color;
                if (l.Icon != null) json["icon"] = l.Icon;
                return json;
            })]),
            ["notes"] = new JsonArray([.. _notes.Values.Where(n => !n.IsBlank).OrderBy(n => n.CreatedAt).Select(n =>
            {
                var json = (JsonObject)n.Json.DeepClone();
                json["labels"] = string.Join(',', n.LabelIds.Where(numbers.ContainsKey).Select(l => numbers[l]));
                json.Remove("changedAt"); json.Remove("photos"); // Backups have no photos.
                return json;
            })]),
        });
    }

    // ---- The file ----------------------------------------------------------------------------

    private void RecordDeleted(string id, string kind, long changedAt)
    {
        var at = Math.Max(Now, changedAt + 1);
        _deleted[id] = (kind, at);
        Put(DeletedKind, id, new JsonObject { ["kind"] = kind, ["deletedAt"] = at });
        Changed?.Invoke();
    }

    /// <summary>Forgets that an id was deleted, and returns a change time that beats the deletion.</summary>
    private long Revive(string id)
    {
        if (!_deleted.Remove(id, out var was)) return Now;
        Run("DELETE FROM items WHERE kind='deleted' AND id=$id", ("$id", id));
        return Math.Max(Now, was.At + 1);
    }

    private void InTransaction(Action work)
    {
        if (_transaction != null) { work(); return; }
        using var t = _transaction = _db.BeginTransaction();
        try { work(); t.Commit(); }
        catch
        {
            // Nothing reached the disk after all, so these still need saving.
            foreach (var (note, first) in _saving) { note.Dirty = true; if (first) _stored.Remove(note.Id); }
            for (var i = _undo.Count - 1; i >= 0; i--) _undo[i]();
            throw;
        }
        finally { _transaction = null; _saving.Clear(); _undo.Clear(); }
    }

    private SqliteCommand Command(string sql, params (string Name, object Value)[] values)
    {
        var c = _db.CreateCommand();
        c.CommandText = sql;
        c.Transaction = _transaction;
        foreach (var (name, value) in values) c.Parameters.AddWithValue(name, value);
        return c;
    }

    private void Run(string sql, params (string Name, object Value)[] values)
    {
        using var c = Command(sql, values);
        c.ExecuteNonQuery();
    }

    internal void Raw(string sql) => Run(sql); // For tests.
    internal void ForgetLooks(string label) { _labels[label].Json.Remove("color"); _labels[label].Json.Remove("icon"); } // For tests: as an older app would have it.

    private void Put(string kind, string id, JsonObject json) =>
        Run("INSERT OR REPLACE INTO items (kind, id, data) VALUES ($kind, $id, $data)", ("$kind", kind), ("$id", id), ("$data", Seal(json, $"{kind}/{id}")));

    /// <summary>iv (12) | ciphertext | tag (16). The entry's place is authenticated, so entries can't be swapped around.</summary>
    private byte[] Seal(JsonObject json, string place) => SealWith(_key, Encoding.UTF8.GetBytes(json.ToJsonString()), place);

    private static byte[] SealWith(byte[] key, byte[] plain, string place)
    {
        var data = new byte[IvLength + plain.Length + TagLength];
        RandomNumberGenerator.Fill(data.AsSpan(0, IvLength));
        using var aes = new AesGcm(key, TagLength);
        aes.Encrypt(data.AsSpan(0, IvLength), plain, data.AsSpan(IvLength, plain.Length), data.AsSpan(^TagLength..), Encoding.UTF8.GetBytes(place));
        return data;
    }

    private JsonObject Unseal(byte[] data, string place) => JsonNode.Parse(UnsealWith(_key, data, place)) as JsonObject ?? throw new CryptographicException("Not a note");

    private static byte[] UnsealWith(byte[] key, byte[] data, string place)
    {
        if (data.Length < IvLength + TagLength) throw new CryptographicException("Too short");
        var plain = new byte[data.Length - IvLength - TagLength];
        using var aes = new AesGcm(key, TagLength);
        aes.Decrypt(data.AsSpan(0, IvLength), data.AsSpan(IvLength, plain.Length), data.AsSpan(^TagLength..), plain, Encoding.UTF8.GetBytes(place));
        return plain;
    }
}
