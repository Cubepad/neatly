using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Neatly.Core.Sync;

public enum SyncProblem
{
    /// <summary>The sync folder isn't there, such as when its drive is unplugged.</summary>
    FolderMissing,
    /// <summary>This device's part of the folder is missing or empty. Nothing is written until the person says to put it back.</summary>
    OwnFilesMissing,
    /// <summary>Sync was started separately on two devices.</summary>
    TwoKeys,
    /// <summary>The person has to sign in to Google again.</summary>
    SignedOut,
    /// <summary>There's no room left in the Google account.</summary>
    StorageFull,
}

/// <summary>Syncing stopped without changing anything, because the person needs to decide something.</summary>
public sealed class SyncStoppedException(SyncProblem problem) : Exception(problem.ToString())
{
    public SyncProblem Problem => problem;
}

/// <summary>Another device in the folder. The details are null if its device file is missing or can't be read.</summary>
public sealed record OtherDevice(string Id, string? Name, int? TrashDays, long? LastWrote);

/// <summary>What a sync did, for the app to show.</summary>
public sealed class SyncReport
{
    /// <summary>Notes that were added, changed or removed here. Labels may have changed too.</summary>
    public HashSet<string> ChangedNotes { get; } = [];
    public bool LabelsChanged { get; set; }
    /// <summary>Notes with text now in Version history because it couldn't be merged, and the device it's from.</summary>
    public List<(string NoteId, string Device)> Conflicts { get; } = [];
    /// <summary>Files that have failed to open for over a day.</summary>
    public List<string> Unreadable { get; } = [];
    /// <summary>Some notes need a newer version of Neatly.</summary>
    public bool NeedsUpdate { get; set; }
    /// <summary>Notes too big to sync.</summary>
    public List<string> TooBig { get; } = [];
    public IReadOnlyList<OtherDevice> Devices { get; set; } = [];
    public int Written { get; set; }
    /// <summary>Photos that notes here have but that haven't arrived in the folder yet. Set by <see cref="Syncer.Photos"/>.</summary>
    public int PhotosWaiting { get; set; }
}

/// <summary>
/// Keeps a <see cref="NoteStore"/> in step with a sync folder, by the rules in spec/sync.md.
///
/// A sync has several steps, so that slow files never hold up the window: <see cref="Read"/> and
/// <see cref="Write"/> only touch the folder and can run on another thread; <see cref="Merge"/> and
/// <see cref="Finish"/> only touch the store and must run on its thread. <see cref="Photos"/> comes last,
/// on any thread, so that a lot of photos doesn't hold up the notes. Run one sync at a time.
/// </summary>
public sealed class Syncer
{
    private const long Day = 24 * 60 * 60_000L;
    private const string Notes = "notes", LabelsFolder = "labels", Deleted = "deleted", PhotosFolder = "photos", Extension = ".nsync";

    private sealed class Entry(SyncDoc doc)
    {
        public SyncDoc Doc = doc;
        /// <summary>The folder has this version.</summary>
        public bool Written;
        /// <summary>The note's own ChangedAt when it last matched.</summary>
        public long? LocalAt;
    }
    /// <summary>A file of another device's, as it was when last read. Failed is when it first wouldn't open.</summary>
    private sealed record FileState(long Size, long Modified, long? Failed);
    private sealed record State(string DeviceId, SyncKey Key, string KeyJson, long Writes, long WroteAt, long FullAt, string Name, bool Started);

    private readonly NoteStore _store;
    private readonly ISyncFolder _folder;
    private readonly string _version;
    private readonly Func<long> _clock;
    private State _state;
    private readonly Dictionary<string, Entry> _docs = [];
    private readonly Dictionary<string, FileState> _files = [];

    /// <summary>Notes to leave alone for now, such as one being edited. Their changes wait for a later sync.</summary>
    public Func<Note, bool> IsHeld { get; set; } = _ => false;
    public string DeviceId => _state.DeviceId;
    public string KeyId => _state.Key.Id;

    private Syncer(NoteStore store, ISyncFolder folder, State state, string version, Func<long>? clock) => (_store, _folder, _state, _version, _clock) = (store, folder, state, version, clock ?? (() => NoteStore.Now));

    // ---- Turning it on and off -----------------------------------------------------------------

    /// <summary>The key files already in a folder, by device.</summary>
    public static IReadOnlyDictionary<string, string> KeysIn(ISyncFolder folder) => KeysIn(folder, folder.Folders());

    private static Dictionary<string, string> KeysIn(ISyncFolder folder, IEnumerable<string> devices)
    {
        var found = new Dictionary<string, string>();
        foreach (var d in devices.Where(IsId))
        {
            if (folder.Read(d + "/key.json", 64 * 1024) is not { } data) continue;
            var json = Encoding.UTF8.GetString(data);
            try { SyncKey.IdIn(json); found[d] = json; } catch (InvalidDataException) { /* Still copying. */ }
        }
        return found;
    }

    /// <summary>A sync key, and the same key locked with the password.</summary>
    public sealed record Unlocked(SyncKey Key, string Json);

    /// <summary>Makes a new key, for a folder with none. This and <see cref="OpenKey"/> are slow on purpose, so keep them off the window's thread.</summary>
    public static Unlocked NewKey(ISyncFolder folder, string password)
    {
        if (KeysIn(folder).Count > 0) throw new InvalidOperationException("This folder already has synced notes");
        var key = SyncKey.New();
        return new(key, key.Lock(password));
    }

    /// <summary>
    /// Opens the key that's in the folder. Null if there's none yet, which means it hasn't finished copying.
    /// <paramref name="except"/> skips one key, for switching to another device's after <see cref="SyncProblem.TwoKeys"/>.
    /// </summary>
    public static Unlocked? OpenKey(ISyncFolder folder, string password, string? except = null)
    {
        var keys = KeysIn(folder).Values.Where(k => SyncKey.IdIn(k) != except).ToList();
        if (keys.Count == 0) return null;
        var key = OpenAny(keys, password);
        return new(key, key.Lock(password));
    }

    /// <summary>Makes a new key. Only for a folder with none: otherwise use <see cref="Join"/>.</summary>
    public static Syncer Start(NoteStore store, ISyncFolder folder, string password, string deviceName, string version, Func<long>? clock = null) =>
        TurnOn(store, folder, NewKey(folder, password), deviceName, version, clock);

    /// <summary>Uses the key that's in the folder. Null if there's none yet, which means it hasn't finished copying.</summary>
    public static Syncer? Join(NoteStore store, ISyncFolder folder, string password, string deviceName, string version, Func<long>? clock = null) =>
        OpenKey(folder, password) is { } key ? TurnOn(store, folder, key, deviceName, version, clock) : null;

    /// <summary>Devices can have different passwords for a while after one is changed, and any of them will do.</summary>
    private static SyncKey OpenAny(IEnumerable<string> keys, string password)
    {
        SyncKey.WrongPasswordException? wrong = null;
        foreach (var k in keys)
            try { return SyncKey.Unlock(k, password); } catch (SyncKey.WrongPasswordException e) { wrong = e; }
        throw wrong!;
    }

    public static Syncer TurnOn(NoteStore store, ISyncFolder folder, Unlocked key, string name, string version, Func<long>? clock = null)
    {
        var s = new Syncer(store, folder, new(SyncId.New(), key.Key, key.Json, 0, 0, 0, name, false), version, clock);
        store.Together(() => { store.ForgetSync(); s.SaveState(); });
        return s;
    }

    /// <summary>Carries on with sync if it was turned on, or null.</summary>
    public static Syncer? Resume(NoteStore store, ISyncFolder folder, string version, Func<long>? clock = null)
    {
        if (store.LoadSync("state").Select(s => s.Json).FirstOrDefault() is not { } o) return null;
        var s = new Syncer(store, folder, ReadState(o), version, clock);
        s.Load();
        return s;
    }

    /// <summary>Turns sync off. The notes stay here, and this device's files stay in the folder.</summary>
    public void Stop() => _store.Together(_store.ForgetSync);

    /// <summary>Changes the password on this device. The old one keeps working until every device has changed.</summary>
    public void ChangePassword(string password) => UsePassword(_state.Key.Lock(password));
    /// <summary>The same in two steps, because the first is slow and can run on any thread.</summary>
    public string LockKey(string password) => _state.Key.Lock(password);
    public void UsePassword(string lockedKey) => Save(_state with { KeyJson = lockedKey, WroteAt = 0 });

    /// <summary>Switches to another device's key, after <see cref="SyncProblem.TwoKeys"/>, and writes everything again with it.</summary>
    public void UseKey(Unlocked key)
    {
        // These were locked with the old key. The next sync writes them again.
        foreach (var name in PhotosIn(_folder, DeviceId)) _folder.Delete(PhotoPath(DeviceId, name) + Extension);
        Save(_state with { Key = key.Key, KeyJson = key.Json, WroteAt = 0 }, writeAll: true);
    }

    /// <summary>
    /// Takes a device that's no longer used out of the folder. Sync just before, so that everything it wrote
    /// is here, and again afterwards, so that this device writes any photos only it had.
    /// </summary>
    public void RemoveDevice(string id)
    {
        if (id == DeviceId || SyncId.Clean(id) != id) throw new ArgumentException("Not another device");
        _folder.Delete(id);
    }

    /// <summary>Puts this device's files back after <see cref="SyncProblem.OwnFilesMissing"/>.</summary>
    public void WriteAllAgain() => Save(_state with { Started = false }, writeAll: true);

    private void Save(State state, bool writeAll = false) => Safely(() =>
    {
        _state = state;
        SaveState();
        if (writeAll) foreach (var (id, e) in _docs) { e.Written = false; SaveDoc(id, e); }
    });

    // ---- What this device remembers ------------------------------------------------------------

    private void SaveState() => _store.PutSync("state", "main", new JsonObject
    {
        ["deviceId"] = _state.DeviceId, ["keyId"] = _state.Key.Id, ["key"] = Convert.ToBase64String(_state.Key.Key), ["keyJson"] = _state.KeyJson,
        ["writes"] = _state.Writes, ["wroteAt"] = _state.WroteAt, ["fullAt"] = _state.FullAt, ["name"] = _state.Name, ["started"] = _state.Started,
    });

    private static State ReadState(JsonObject o) => new(Note.Str(o, "deviceId"), new(Note.Str(o, "keyId"), Convert.FromBase64String(Note.Str(o, "key"))), Note.Str(o, "keyJson"),
        Note.Long(o, "writes") ?? 0, Note.Long(o, "wroteAt") ?? 0, Note.Long(o, "fullAt") ?? 0, Note.Str(o, "name"), Note.Bool(o, "started"));

    private void SaveDoc(string id, Entry e) => _store.PutSync("doc", id, new JsonObject
    {
        ["kind"] = e.Doc.Kind, ["record"] = e.Doc.IsRecord, ["written"] = e.Written, ["localAt"] = e.LocalAt, ["doc"] = e.Doc.ToJson(),
    });

    private void SaveFile(string path, FileState f)
    {
        if (_files.GetValueOrDefault(path) == f) return;
        _files[path] = f;
        _store.PutSync("file", path, new JsonObject { ["size"] = f.Size, ["modified"] = f.Modified, ["failed"] = f.Failed });
    }

    private void Load()
    {
        _docs.Clear(); _files.Clear();
        _state = ReadState(_store.LoadSync("state").Single().Json);
        foreach (var (id, o) in _store.LoadSync("doc"))
            _docs[id] = new(SyncDoc.Parse((JsonObject)o["doc"]!, Note.Str(o, "kind"), id, Note.Bool(o, "record"))) { Written = Note.Bool(o, "written"), LocalAt = Note.Long(o, "localAt") };
        foreach (var (path, o) in _store.LoadSync("file")) _files[path] = new(Note.Long(o, "size") ?? 0, Note.Long(o, "modified") ?? 0, Note.Long(o, "failed"));
    }

    /// <summary>All of it is saved, or none of it is and memory goes back to match.</summary>
    private void Safely(Action work)
    {
        try { _store.Together(work); }
        catch { Load(); throw; }
    }

    // ---- 1. Reading the folder -----------------------------------------------------------------

    internal sealed record Found(string Path, string Device, string Id, long Size, long Modified, SyncDoc? Doc, bool Newer);
    /// <summary>What was in the folder.</summary>
    public sealed class Scan
    {
        internal List<OtherDevice> Devices = [];
        internal List<Found> Files = [];
        /// <summary>For notes that may have something to clear, every other device's version of them.</summary>
        internal Dictionary<string, SyncDoc?[]> Others = [];
        internal HashSet<string> Own = [];
        internal bool Full, IdInUse;
        /// <summary>Which other devices' subfolders have each photo.</summary>
        internal Dictionary<string, List<string>> Photos = [];
        internal HashSet<string> OwnPhotos = [];
    }

    private static bool IsId(string s) => SyncId.Clean(s) == s;

    private static IEnumerable<(string Folder, string Id, FileEntry File)> List(ISyncFolder folder, string device) =>
        ((string[])[LabelsFolder, Notes, Deleted]).SelectMany(f => folder.Files($"{device}/{f}")
            .Where(e => e.Name.EndsWith(Extension, StringComparison.Ordinal) && IsId(e.Name[..^Extension.Length])).Select(e => (f, e.Name[..^Extension.Length], e)));

    private static string PhotoPath(string device, string name) => $"{device}/{PhotosFolder}/{name}";
    private static List<string> PhotosIn(ISyncFolder folder, string device) => [.. folder.Files($"{device}/{PhotosFolder}")
        .Where(f => f.Name.EndsWith(Extension, StringComparison.Ordinal)).Select(f => f.Name[..^Extension.Length]).Where(LocalChanges.IsPhotoName)];

    private static byte[]? OpenFile(ISyncFolder folder, SyncKey key, string path) =>
        folder.Read(path + Extension, SyncFile.MaxBytes + 1024) is { } data ? key.Open(path, data) : null;

    private static SyncDoc ReadDoc(ISyncFolder folder, SyncKey key, string device, string kindFolder, string id)
    {
        var o = SyncFile.ParseJson(OpenFile(folder, key, $"{device}/{kindFolder}/{id}") ?? throw new InvalidDataException("Missing or too big"));
        var record = kindFolder == Deleted;
        var kind = record ? Note.Str(o, "kind") : kindFolder == LabelsFolder ? SyncDoc.LabelKind : SyncDoc.NoteKind;
        if (kind is not (SyncDoc.LabelKind or SyncDoc.NoteKind)) throw new InvalidDataException("Unknown kind");
        return SyncDoc.Parse(o, kind, id, record);
    }

    /// <summary>Reads what other devices have changed. <paramref name="everything"/> reads all their files again.</summary>
    public Scan Read(bool everything = false)
    {
        var (state, scan) = (_state, new Scan());
        if (!_folder.Exists) throw new SyncStoppedException(SyncProblem.FolderMissing);
        var devices = _folder.Folders().Where(IsId).ToList();
        foreach (var (_, json) in KeysIn(_folder, devices).Where(k => k.Key != state.DeviceId))
            if (SyncKey.IdIn(json) != state.Key.Id) throw new SyncStoppedException(SyncProblem.TwoKeys);

        // This device's own files.
        var own = List(_folder, state.DeviceId).ToList();
        scan.Own = [.. own.Select(f => $"{f.Folder}/{f.Id}")];
        if (state.Started && (!devices.Contains(state.DeviceId) || own.Count == 0 && _docs.Values.Any(d => d.Written))) throw new SyncStoppedException(SyncProblem.OwnFilesMissing);
        scan.IdInUse = Device(state.DeviceId).Writes > state.Writes;

        scan.Full = everything || state.FullAt < _clock() - 7 * Day || state.FullAt > _clock();
        var others = devices.Where(d => d != state.DeviceId).ToList();
        // A copy of this app has the same id, so what's there under it isn't this device's any more.
        if (scan.IdInUse) others.Add(state.DeviceId);
        if (!scan.IdInUse) scan.OwnPhotos = [.. PhotosIn(_folder, state.DeviceId)];
        foreach (var d in others)
            foreach (var name in PhotosIn(_folder, d))
                if (scan.Photos.TryGetValue(name, out var there)) there.Add(d); else scan.Photos[name] = [d];

        var changed = new List<(string Path, string Device, string Folder, string Id, FileEntry File)>();
        var listed = new HashSet<string>();
        foreach (var d in others)
        {
            var (name, days, _, at) = Device(d);
            scan.Devices.Add(new(d, name, days, at));
            foreach (var (folder, id, f) in List(_folder, d))
            {
                var path = $"{d}/{folder}/{id}";
                listed.Add(path);
                var was = _files.GetValueOrDefault(path);
                if (scan.Full || was is not { Failed: null } || was.Size != f.Size || was.Modified != f.Modified) changed.Add((path, d, folder, id, f));
            }
        }
        var found = new List<Found>();
        foreach (var some in changed.Chunk(100))
        {
            _folder.Expect([.. some.Select(f => f.Path + Extension)]);
            foreach (var (path, d, folder, id, f) in some)
            {
                SyncDoc? doc = null; var newer = false;
                try { doc = ReadDoc(_folder, state.Key, d, folder, id); }
                catch (NewerFormatException) { newer = true; }
                catch (Exception e) when (e is InvalidDataException or IOException or UnauthorizedAccessException) { /* Still copying, or damaged. */ }
                found.Add(new(path, d, id, f.Size, f.Modified, doc, newer));
            }
        }
        scan.Files = found;

        // Something can be cleared only when the last device catches up, so only look when a file has changed.
        var read = found.ToDictionary(f => f.Path, f => f.Doc);
        foreach (var same in found.Where(f => f.Doc != null).GroupBy(f => f.Id))
            if (_docs.GetValueOrDefault(same.Key)?.Doc.HasLeftovers == true || same.Any(f => f.Doc!.HasLeftovers || f.Doc.IsRecord)) scan.Others[same.Key] = [.. others.Select(d => Theirs(d, same.Key))];
        return scan;

        // While a file is being swapped for a deletion record, or back, both can be there: both count.
        SyncDoc? Theirs(string device, string id)
        {
            SyncDoc? all = null;
            foreach (var folder in (string[])[LabelsFolder, Notes, Deleted])
            {
                var path = $"{device}/{folder}/{id}";
                if (!listed.Contains(path)) continue;
                try
                {
                    var doc = read.TryGetValue(path, out var known) ? known : ReadDoc(_folder, state.Key, device, folder, id);
                    if (doc == null || all != null && all.Kind != doc.Kind) return null;
                    all = all == null ? doc : SyncDoc.Merge(all, doc);
                }
                catch (Exception e) when (e is InvalidDataException or IOException or UnauthorizedAccessException or NewerFormatException) { return null; }
            }
            return all;
        }

        (string? Name, int? TrashDays, long? Writes, long? At) Device(string id)
        {
            try
            {
                if (OpenFile(_folder, state.Key, id + "/device") is not { } data) return default;
                var o = SyncFile.ParseJson(data);
                return (Note.Str(o, "name"), (int?)Note.Long(o, "trashDays"), Note.Long(o, "writes"), Note.Long(o, "wroteAt"));
            }
            catch (Exception e) when (e is InvalidDataException or IOException or UnauthorizedAccessException or NewerFormatException) { return default; }
        }
    }

    // ---- 2. Merging it with the store ----------------------------------------------------------

    /// <summary>Files for <see cref="Write"/> to write, in order, then what to delete.</summary>
    public sealed class Changes
    {
        public SyncReport Report { get; } = new();
        internal List<(string Folder, string Id, SyncDoc Doc, byte[] Json)> Files = [];
        internal List<(string Id, string Path)> Unwanted = [];
        internal byte[]? DeviceJson;
        /// <summary>Every photo that belongs to a note, and where they were in the folder.</summary>
        internal HashSet<string> Photos = [];
        internal Dictionary<string, List<string>> PhotosElsewhere = [];
        internal HashSet<string> OwnPhotos = [];
        internal List<string> UnwantedPhotos = [];
    }

    /// <summary>Takes in what's changed here, merges what other devices changed, and works out what to write.</summary>
    public Changes Merge(Scan scan)
    {
        var changes = new Changes();
        var report = changes.Report;
        report.Devices = scan.Devices;
        Safely(() =>
        {
            if (scan.IdInUse)
            {
                _state = _state with { DeviceId = SyncId.New(), Writes = 0, WroteAt = 0, Started = false };
                scan.Own.Clear();
                foreach (var (id, e) in _docs) if (e.Written) { e.Written = false; SaveDoc(id, e); }
            }
            Absorb();
            // A colour can have arrived before this app knew what it was.
            foreach (var l in _store.Labels.ToList()) if (_docs.GetValueOrDefault(l.Id)?.Doc is { Kind: SyncDoc.LabelKind, Gone: false } doc && Differs(doc, l)) ShowLabel(l.Id, report);
            var found = scan.Files;
            var labels = MergeAll(found.Where(f => f.Doc?.Kind == SyncDoc.LabelKind), scan, report);
            foreach (var id in labels) ShowLabel(id, report);
            JoinSameNames(labels, report);
            var notes = MergeAll(found.Where(f => f.Doc?.Kind == SyncDoc.NoteKind), scan, report);
            foreach (var (id, e) in _docs) if (e.Doc.Kind == SyncDoc.NoteKind && (notes.Contains(id) || labels.Any(l => e.Doc.Parts.ContainsKey("labels/" + l)))) Show(id, e, report);
            JoinCopies(notes, report);
            MoveToSameName(report);
            foreach (var f in found.Where(f => f.Doc == null))
            {
                report.NeedsUpdate |= f.Newer;
                if (f.Newer) continue;
                var since = _files.GetValueOrDefault(f.Path)?.Failed ?? _clock();
                SaveFile(f.Path, new(f.Size, f.Modified, since));
                if (since < _clock() - Day) report.Unreadable.Add(f.Path);
            }
            foreach (var (id, e) in _docs)
            {
                // Clearing doesn't change what anyone sees, only what's kept.
                if (!e.Doc.HasLeftovers || !(scan.Others.TryGetValue(id, out var others) || scan.Devices.Count == 0)) continue;
                var cleared = e.Doc.Clear(others ?? []);
                if (cleared != e.Doc) Set(id, e, cleared);
            }
            if (scan.Full)
            {
                _state = _state with { FullAt = _clock() };
                foreach (var path in _files.Keys.Except(found.Select(f => f.Path)).ToList()) { _files.Remove(path); _store.RemoveSync("file", path); }
            }
            Plan(scan, changes);
            PlanPhotos(scan, changes);
            SaveState();
        });

        // The longest time any device wants. If one can't be read, wait.
        if (scan.Devices.All(d => d.TrashDays != null)) report.ChangedNotes.UnionWith(_store.PurgeTrash(scan.Devices.Select(d => d.TrashDays!.Value).Append(_store.TrashDays).Max()));
        return changes;
    }

    private void Set(string id, Entry e, SyncDoc doc)
    {
        e.Doc = doc; e.Written = false;
        SaveDoc(id, e);
    }

    private bool KnowsLabel(string id) => _store.LabelById(id) != null || _docs.ContainsKey(id);

    /// <summary>Stamps what's changed here since last time. Call it soon after a change, so its time is right even if the folder can't be reached.</summary>
    public void TakeChanges() => Safely(Absorb);

    /// <summary>Stamps everything that's changed here since last time.</summary>
    private void Absorb()
    {
        foreach (var l in _store.Labels.ToList())
        {
            var label = NoteStore.Local(l);
            Take(l.Id, SyncDoc.LabelKind, label.ChangedAt, was => LocalChanges.AbsorbLabel(was, l.Id, label, _state.DeviceId));
        }
        foreach (var n in _store.Notes)
            // One that's being edited waits until it's been saved, and a blank one until there's something in it.
            if (!n.Dirty && _store.IsStored(n.Id) && !(n.IsBlank && !_docs.ContainsKey(n.Id)))
                Take(n.Id, SyncDoc.NoteKind, n.ChangedAt, was => LocalChanges.Absorb(was, n.Id, NotMovedOn(was, NoteStore.Local(n)), _state.DeviceId, KnowsLabel));
        // Locking a note takes it out of sync: to the other devices, it's deleted. Removing the lock brings it back.
        foreach (var (id, at) in _store.LockedIds)
            if (_docs.GetValueOrDefault(id) is { Doc.Gone: false } e) Set(id, e, LocalChanges.Delete(e.Doc, id, SyncDoc.NoteKind, at, _state.DeviceId));
        foreach (var (id, (kind, at)) in _store.Deletions)
        {
            if (kind is not (SyncDoc.NoteKind or SyncDoc.LabelKind)) continue;
            var e = _docs.GetValueOrDefault(id);
            var doc = LocalChanges.Delete(e?.Doc, id, kind, at, _state.DeviceId);
            if (doc != e?.Doc) Set(id, e ?? (_docs[id] = new(doc)), doc);
        }
    }

    private void Take(string id, string kind, long at, Func<SyncDoc?, SyncDoc> absorb)
    {
        var e = _docs.GetValueOrDefault(id);
        if (e != null && (e.LocalAt == at && !e.Doc.Gone || e.Doc.Kind != kind)) return;
        var doc = absorb(e?.Doc);
        var same = doc == e?.Doc;
        e ??= _docs[id] = new(doc);
        e.LocalAt = at;
        if (same) SaveDoc(id, e); else Set(id, e, doc);
    }

    /// <summary>
    /// When a repeating reminder goes off, this app moves the note on to the next time. That isn't a change, or it
    /// could undo someone changing the reminder on another device. The doc keeps the time that was chosen, and each
    /// device works out the next one from it.
    /// </summary>
    private static LocalNote NotMovedOn(SyncDoc? doc, LocalNote note) =>
        doc is { Gone: false } && doc.Parts["reminder"].Value is JsonObject r && r["at"]?.GetValue<long>() is { } chosen && note.Repeat == r["repeat"]!.GetValue<string>()
            && Repeats.Reaches(note.Repeat, chosen, note.ReminderAt) ? note with { ReminderAt = chosen } : note;

    /// <summary>For each merged note, how it was here before, and text it no longer shows, to go in Version history.</summary>
    private readonly Dictionary<string, (Content? Before, List<Content> Lost)> _merged = [];

    /// <summary>Merges files into this device's versions. Returns the ones that changed.</summary>
    private HashSet<string> MergeAll(IEnumerable<Found> files, Scan scan, SyncReport report)
    {
        _merged.Clear();
        var changed = new HashSet<string>();
        foreach (var f in files.ToList())
        {
            var note = _store.Find(f.Id);
            if (f.Doc!.Kind == SyncDoc.NoteKind && (note != null ? note.Dirty || IsHeld(note) : _store.IsStored(f.Id) && !(f.Doc.Gone && _docs.GetValueOrDefault(f.Id)?.Doc.Gone == true))) continue; // Not marked as read, so it's here again next time. Agreeing that a locked note is gone is fine, though.
            var e = _docs.GetValueOrDefault(f.Id);
            if (e != null && e.Doc.Kind != f.Doc.Kind) continue;
            var lost = new List<Content>();
            var doc = e == null ? f.Doc : SyncDoc.Merge(e.Doc, f.Doc, lost);
            if (e == null || !JsonNode.DeepEquals(doc.ToJson(), e.Doc.ToJson()))
            {
                _merged.TryAdd(f.Id, (e?.Doc.Content, []));
                _merged[f.Id].Lost.AddRange(lost);
                Set(f.Id, e ?? (_docs[f.Id] = new(doc)), doc);
                changed.Add(f.Id);
            }
            SaveFile(f.Path, new(f.Size, f.Modified, null));
        }
        return changed;
    }

    // ---- Showing merged notes in the app -------------------------------------------------------

    private void Show(string id, Entry e, SyncReport report)
    {
        var note = _store.Find(id);
        if (note is { Dirty: true } || note != null && IsHeld(note) || note == null && _store.IsStored(id)) return;
        if (e.Doc.Gone)
        {
            if (note == null) return;
            _store.RemoveSynced(note, e.Doc.DeletedAt ?? _clock());
            report.ChangedNotes.Add(id);
            return;
        }
        var now = LocalChanges.View(e.Doc, l => _store.LabelById(l) != null);
        var was = note == null ? null : NoteStore.Local(note);
        if (now.ReminderAt is { } chosen && chosen <= _clock())
            now = now with { ReminderAt = was?.Repeat == now.Repeat && Repeats.Reaches(now.Repeat, chosen, was.ReminderAt) ? was.ReminderAt : Repeats.Next(now.Repeat, chosen, _clock()) ?? chosen };
        var (before, lost) = _merged.GetValueOrDefault(id, (null, []));
        if (note != null)
        {
            var conflicts = 0;
            foreach (var c in lost)
            {
                var from = Writer(c, e.Doc.Content!);
                var name = from == DeviceId ? _state.Name : report.Devices.FirstOrDefault(d => d.Id == from)?.Name ?? "";
                if (!_store.AddConflict(id, c, name)) continue;
                conflicts++;
                report.Conflicts.Add((id, name));
            }
            if (conflicts == 0 && was != now && !SameText(was!, now)) _store.AddVersionBeforeSync(note, before == null ? 0 : Replaced(before, e.Doc.Content!).Where(s => s.Device == DeviceId).Select(s => s.Time).DefaultIfEmpty(0).Max());
        }
        if (was != now) { note = _store.ApplySynced(id, now); report.ChangedNotes.Add(id); }
        e.LocalAt = note!.ChangedAt;
        SaveDoc(id, e);
    }

    private static bool SameText(LocalNote a, LocalNote b) => a.Title == b.Title && a.Text == b.Text && a.IsChecklist == b.IsChecklist && a.Items.Select(i => (i.Id, i.Text)).SequenceEqual(b.Items.Select(i => (i.Id, i.Text)));

    /// <summary>The stamps of text that was showing and isn't now.</summary>
    private static IEnumerable<Stamp> Replaced(Content before, Content now)
    {
        var shown = now.Shown();
        return before.Shown().Where(t => !shown.ContainsKey(t.Key)).Select(t => t.Value);
    }

    /// <summary>Who wrote the text that isn't showing.</summary>
    private static string? Writer(Content lost, Content now) => Replaced(lost, now).Select(s => (Stamp?)s).Max()?.Device;

    /// <summary>
    /// The same old backup restored on two devices gives its notes different ids. Two notes made in the
    /// same millisecond that say exactly the same are one note, so keep the one with the lower id.
    /// </summary>
    private void JoinCopies(HashSet<string> changed, SyncReport report)
    {
        bool Ready(Note n) => _store.IsStored(n.Id) && !n.Dirty && !IsHeld(n) && _docs.ContainsKey(n.Id);
        ILookup<long, Note>? byTime = null;
        foreach (var id in changed.Order(StringComparer.Ordinal))
        {
            if (_store.Find(id) is not { } note || !Ready(note)) continue;
            byTime ??= _store.Notes.Where(Ready).ToLookup(n => n.CreatedAt);
            foreach (var other in byTime[note.CreatedAt].Where(o => o.Id != id && _store.Find(o.Id) == o && o.IsTrashed == note.IsTrashed && o.Fingerprint == note.Fingerprint && o.Photos.SequenceEqual(note.Photos)))
            {
                var (keep, extra) = string.CompareOrdinal(id, other.Id) < 0 ? (note, other) : (other, note);
                _store.MoveVersions(extra, keep);
                Set(extra.Id, _docs[extra.Id], LocalChanges.Delete(_docs[extra.Id].Doc, extra.Id, SyncDoc.NoteKind, _clock(), DeviceId));
                Show(extra.Id, _docs[extra.Id], report);
                if (extra == note) break;
            }
        }
    }

    private static bool Differs(SyncDoc doc, Label label) => doc.Parts.Text("name") != label.Name
        || doc.Parts.TextOrNull("color") is { Length: > 0 } c && c != label.Color || doc.Parts.TextOrNull("icon") is { Length: > 0 } i && i != label.Icon;

    private void ShowLabel(string id, SyncReport report)
    {
        var e = _docs[id];
        var label = _store.LabelById(id);
        if (e.Doc.Gone)
        {
            if (label != null) { _store.RemoveSyncedLabel(label, e.Doc.DeletedAt ?? _clock()); report.LabelsChanged = true; }
            return;
        }
        if (label == null || Differs(e.Doc, label))
        {
            label = _store.ApplySyncedLabel(id, new(e.Doc.Parts.Text("name"), e.Doc.Parts.TextOrNull("color"), e.Doc.Parts.TextOrNull("icon"), e.Doc.CreatedAt ?? 0, e.Doc.Everything().Values.Max()));
            report.LabelsChanged = true;
        }
        e.LocalAt = NoteStore.Local(label!).ChangedAt;
        SaveDoc(id, e);
    }

    // ---- Labels with the same name -------------------------------------------------------------

    private static string Plain(string name) => name.Trim().ToUpperInvariant();

    /// <summary>Two devices made a label with the same name: keep the one with the lower id.</summary>
    private void JoinSameNames(HashSet<string> changed, SyncReport report)
    {
        foreach (var same in _store.Labels.GroupBy(l => Plain(l.Name)).Where(g => g.Count() > 1).ToList())
        {
            foreach (var extra in same.OrderBy(l => l.Id, StringComparer.Ordinal).Skip(1))
            {
                var e = _docs[extra.Id];
                Set(extra.Id, e, LocalChanges.Delete(e.Doc, extra.Id, SyncDoc.LabelKind, _clock(), DeviceId));
                changed.Add(extra.Id);
                ShowLabel(extra.Id, report);
            }
        }
    }

    /// <summary>
    /// Moves notes from a deleted label to one with the same name. Deleting a label by hand takes it off
    /// every note first, so this only finds notes that had it when two labels became one.
    /// </summary>
    private void MoveToSameName(SyncReport report)
    {
        var live = _store.Labels.GroupBy(l => Plain(l.Name)).ToDictionary(g => g.Key, g => g.Select(l => l.Id).Order(StringComparer.Ordinal).First());
        var moves = _docs.Values.Where(e => e.Doc is { Kind: SyncDoc.LabelKind, IsRecord: false, Gone: true } d && live.ContainsKey(Plain(d.Parts.Text("name")))).Select(e => (From: "labels/" + e.Doc.Id, To: "labels/" + live[Plain(e.Doc.Parts.Text("name"))])).ToList();
        if (moves.Count == 0) return;
        foreach (var (id, e) in _docs)
        {
            if (e.Doc.Kind != SyncDoc.NoteKind || e.Doc.Gone || !moves.Any(m => e.Doc.Parts.Flag(m.From))) continue;
            if (_store.Find(id) is not { Dirty: false } note || IsHeld(note)) continue;
            var doc = e.Doc.Copy();
            var stamp = new Stamp(doc.NextTime(_clock()), DeviceId);
            foreach (var (from, to) in moves.Where(m => doc.Parts.Flag(m.From)))
            {
                doc.Parts[from] = new(stamp, false);
                if (!doc.Parts.Flag(to)) doc.Parts[to] = new(stamp, true);
            }
            Set(id, e, doc);
            _merged.Remove(id);
            Show(id, e, report);
        }
    }

    // ---- 3. Writing this device's files --------------------------------------------------------

    private static string FolderOf(SyncDoc d) => d.IsRecord ? Deleted : d.Kind == SyncDoc.LabelKind ? LabelsFolder : Notes;

    private void Plan(Scan scan, Changes changes)
    {
        foreach (var (id, e) in _docs.OrderBy(d => d.Value.Doc.Kind, StringComparer.Ordinal)) // Labels go before notes.
        {
            var folder = FolderOf(e.Doc);
            foreach (var other in (string[])[Notes, LabelsFolder, Deleted]) if (other != folder && scan.Own.Contains($"{other}/{id}")) changes.Unwanted.Add((id, $"{other}/{id}"));
            if (e.Written && scan.Own.Contains($"{folder}/{id}")) continue;
            var json = Encoding.UTF8.GetBytes(e.Doc.ToJson().ToJsonString());
            if (json.Length > SyncFile.MaxBytes) { changes.Report.TooBig.Add(id); continue; }
            changes.Files.Add((folder, id, e.Doc, json));
        }
        // Writing it every time would set every device off writing in turn, forever.
        if (changes.Files.Count > 0 || changes.Unwanted.Count > 0 || Math.Abs(_clock() - _state.WroteAt) > Day)
        {
            // Remembered before it's written: the file must never be ahead unless another copy of the app wrote it.
            _state = _state with { Writes = _state.Writes + 1, WroteAt = _clock() };
            changes.DeviceJson = Encoding.UTF8.GetBytes(new JsonObject
            {
                ["format"] = 1, ["name"] = _state.Name, ["app"] = "windows", ["appVersion"] = _version, ["trashDays"] = _store.TrashDays, ["writes"] = _state.Writes, ["wroteAt"] = _state.WroteAt,
            }.ToJsonString());
        }
    }

    /// <summary>Writes what <see cref="Merge"/> asked for. Throws if the folder stops working; the rest is written next time.</summary>
    public void Write(Changes changes)
    {
        if (changes.DeviceJson == null) return;
        var (me, key) = (_state.DeviceId, _state.Key);
        if (!_folder.Exists) throw new SyncStoppedException(SyncProblem.FolderMissing);
        var keyJson = Encoding.UTF8.GetBytes(_state.KeyJson);
        if (_folder.Read(me + "/key.json", 64 * 1024) is not { } now || !now.AsSpan().SequenceEqual(keyJson)) _folder.Write(me + "/key.json", keyJson);
        _folder.Write(me + "/device" + Extension, key.Seal(me + "/device", changes.DeviceJson));
        var failed = new HashSet<string>();
        // Labels go first, because notes name them.
        foreach (var kind in changes.Files.GroupBy(f => f.Folder)) Together.Each([.. kind], _folder.AtOnce, f =>
        {
            var path = $"{me}/{f.Folder}/{f.Id}";
            try { _folder.Write(path + Extension, key.Seal(path, f.Json)); lock (_written) _written.Add((f.Id, f.Doc)); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { lock (failed) failed.Add(f.Id); }
        });
        Together.Each([.. changes.Unwanted.Where(u => !failed.Contains(u.Id))], _folder.AtOnce, u =>
        {
            try { _folder.Delete($"{me}/{u.Path}{Extension}"); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
        });
    }

    private readonly List<(string Id, SyncDoc Doc)> _written = [];

    /// <summary>Remembers what <see cref="Write"/> managed to write.</summary>
    public SyncReport Finish(Changes changes)
    {
        Safely(() =>
        {
            foreach (var (id, doc) in _written)
                if (_docs.GetValueOrDefault(id) is { } e && e.Doc == doc) { e.Written = true; SaveDoc(id, e); }
            if (changes.DeviceJson != null && !_state.Started) { _state = _state with { Started = true }; SaveState(); }
        });
        changes.Report.Written = _written.Count;
        _written.Clear();
        return changes.Report;
    }

    // ---- 4. Photos -----------------------------------------------------------------------------

    private void PlanPhotos(Scan scan, Changes changes)
    {
        var known = new HashSet<string>();
        foreach (var e in _docs.Values.Where(e => e.Doc.Kind == SyncDoc.NoteKind))
        {
            var gone = e.Doc.Gone;
            foreach (var part in e.Doc.Parts.Keys)
            {
                if (!part.StartsWith("photos/", StringComparison.Ordinal) || part[7..] is var name && !LocalChanges.IsPhotoName(name)) continue;
                known.Add(name);
                if (!gone && e.Doc.Parts.Number(part) != null) changes.Photos.Add(name);
            }
        }
        (changes.PhotosElsewhere, changes.OwnPhotos) = (scan.Photos, scan.OwnPhotos);

        var unused = _store.LoadSync("photo").ToDictionary(p => p.Id, p => Note.Long(p.Json, "unused") ?? 0);
        foreach (var name in scan.OwnPhotos.Where(p => !changes.Photos.Contains(p)))
        {
            var since = unused.TryGetValue(name, out var s) && s <= _clock() ? s : _clock();
            // If no note mentions it at all, every device knows its note was deleted. Otherwise a device
            // that hasn't synced yet could still bring it back.
            if (!known.Contains(name) || since < _clock() - 30 * Day) { changes.UnwantedPhotos.Add(name); continue; }
            if (!unused.Remove(name)) _store.PutSync("photo", name, new JsonObject { ["unused"] = since });
        }
        foreach (var name in unused.Keys) _store.RemoveSync("photo", name);
    }

    /// <summary>
    /// Copies photos both ways: fetches ones that notes here are missing, and writes ones that no device's
    /// subfolder has. Returns the names that arrived. Whatever fails is tried again next time.
    /// </summary>
    public IReadOnlyList<string> Photos(Changes changes, CancellationToken stop = default)
    {
        var (me, key, here, arrived) = (_state.DeviceId, _state.Key, _store.Photos.Names(), new List<string>());
        if (!_folder.Exists) throw new SyncStoppedException(SyncProblem.FolderMissing);
        Together.Each(changes.Photos, _folder.AtOnce, name =>
        {
            var there = changes.PhotosElsewhere.GetValueOrDefault(name, []);
            var own = changes.OwnPhotos.Contains(name);
            try
            {
                if (here.Contains(name))
                {
                    if (!own && there.Count == 0 && _store.Photos.Read(name) is { } image) _folder.Write(PhotoPath(me, name) + Extension, key.Seal(PhotoPath(me, name), image));
                }
                else if (there.Concat(own ? [me] : []).Any(d => Fetch(d, name))) lock (arrived) arrived.Add(name);
                else lock (arrived) changes.Report.PhotosWaiting++;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
        }, stop);
        Together.Each(changes.UnwantedPhotos, _folder.AtOnce, name =>
        {
            try { _folder.Delete(PhotoPath(me, name) + Extension); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
        }, stop);
        return arrived;

        bool Fetch(string device, string name)
        {
            try
            {
                if (_folder.Read(PhotoPath(device, name) + Extension, PhotoStore.MaxBytes + 1024) is not { } data) return false;
                _store.Photos.Save(name, key.Open(PhotoPath(device, name), data));
                return true;
            }
            catch (Exception e) when (e is InvalidDataException or NewerFormatException) { return false; } // Still copying, or not a photo.
        }
    }

    /// <summary>A whole sync on this thread.</summary>
    public SyncReport Sync(bool everything = false)
    {
        TakeChanges();
        var changes = Merge(Read(everything));
        try { Write(changes); }
        finally { Finish(changes); }
        Photos(changes);
        return changes.Report;
    }
}
