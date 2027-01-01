using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Neatly.Core;

/// <summary>
/// Locked notes: a second layer of encryption, with a key that's only in memory after you've shown it's you. They're
/// kept apart from <see cref="Notes"/>, so searches, links, labels, backups and sync never come across one.
///
/// The key is made at random and kept twice: sealed with a secret that Windows Hello gives out, and with a recovery
/// code, because resetting a PIN makes Windows throw that secret away.
/// </summary>
public sealed partial class NoteStore
{
    private const string LockedKind = "locked", VaultKind = "vault", Sealed = "sealed";
    private readonly Dictionary<string, Note> _locked = [];
    private byte[]? _vaultKey;
    private PhotoStore? _vaultPhotos;

    /// <summary>Whether any notes have been locked on this PC, so there's a key for them.</summary>
    public bool HasVault { get; private set; }
    public bool IsVaultOpen => _vaultKey != null;
    /// <summary>Locked notes that can be read now. None while they're locked.</summary>
    public IEnumerable<Note> LockedNotes => _locked.Values.Where(n => !n.IsSealed);
    /// <summary>How many there are, whether or not they can be read now.</summary>
    public int LockedCount => _locked.Count;

    /// <summary>Whether a note is still here and can be shown.</summary>
    public bool Has(Note note) => _notes.GetValueOrDefault(note.Id) == note || !note.IsSealed && _locked.GetValueOrDefault(note.Id) == note;

    private IEnumerable<Note> Everything => _notes.Values.Concat(_locked.Values);
    private Note? Any(string id) => _notes.GetValueOrDefault(id) ?? _locked.GetValueOrDefault(id);

    // ---- The key ------------------------------------------------------------------------------

    private JsonObject? VaultRecord()
    {
        using var c = Command("SELECT data FROM items WHERE kind='vault' AND id='key'");
        return c.ExecuteScalar() is byte[] data ? Unseal(data, "vault/key") : null;
    }

    /// <summary>Makes the key, and opens it. Returns the recovery code, which isn't kept anywhere.</summary>
    public string MakeVault(byte[] secret)
    {
        if (HasVault) throw new InvalidOperationException("There's already a key");
        var key = RandomNumberGenerator.GetBytes(32);
        var code = NewCode();
        Put(VaultKind, "key", new JsonObject { ["hello"] = Wrap(key, secret, "hello"), ["code"] = Wrap(key, CodeBytes(code)!, "code") });
        HasVault = true;
        Opened(key);
        return code;
    }

    /// <summary>Opens the locked notes. False if this isn't the secret they were locked with.</summary>
    public bool OpenVault(byte[] secret)
    {
        if (IsVaultOpen) return true;
        if (VaultRecord() is not { } record || Unwrap(Note.Str(record, "hello"), secret, "hello") is not { } key) return false;
        Opened(key);
        return true;
    }

    /// <summary>Whether this is the recovery code.</summary>
    public bool IsCode(string code) => CodeBytes(code) is { } typed && VaultRecord() is { } record && Unwrap(Note.Str(record, "code"), typed, "code") != null;

    /// <summary>Opens the locked notes with the recovery code, and from then on with <paramref name="secret"/>.</summary>
    public bool RecoverVault(string code, byte[] secret)
    {
        if (CodeBytes(code) is not { } typed || VaultRecord() is not { } record || Unwrap(Note.Str(record, "code"), typed, "code") is not { } key) return false;
        record["hello"] = Wrap(key, secret, "hello");
        Put(VaultKind, "key", record);
        if (!IsVaultOpen) Opened(key);
        return true;
    }

    /// <summary>Makes another recovery code. The one before stops working.</summary>
    public string ChangeCode()
    {
        var record = VaultRecord()!;
        var code = NewCode();
        record["code"] = Wrap(_vaultKey!, CodeBytes(code)!, "code");
        Put(VaultKind, "key", record);
        return code;
    }

    /// <summary>Deletes the locked notes and their key. For when neither Windows Hello nor the code can open them.</summary>
    public void DropVault()
    {
        ShutVault();
        InTransaction(() =>
        {
            DeleteForever(_locked.Values);
            Run("DELETE FROM items WHERE kind='vault'");
        });
        HasVault = false;
        foreach (var f in Directory.Exists(LockedFolder) ? Directory.GetFiles(LockedFolder, "*.photo") : []) File.Delete(f);
    }

    private string LockedFolder => Path.Combine(_folder, "locked");

    private void Opened(byte[] key)
    {
        _vaultKey = key;
        Photos.Locked = _vaultPhotos = new(LockedFolder, key);
        var all = true;
        foreach (var n in _locked.Values)
        {
            try { n.Replace(Unlocked(n)); }
            catch (Exception e) when (e is CryptographicException or FormatException or System.Text.Json.JsonException) { all = false; } // Damaged: left alone.
        }
        if (!all) return;
        try { _vaultPhotos.CleanUp(_locked.Values.SelectMany(n => n.Photos).ToHashSet()); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
    }

    /// <summary>Saves the locked notes and forgets their key and what they say. If one can't be saved, this throws and they stay open.</summary>
    public void ShutVault()
    {
        if (_vaultKey == null) return;
        InTransaction(() => { foreach (var n in _locked.Values.ToList()) Save(n); });
        foreach (var n in _locked.Values.Where(n => !_stored.Contains(n.Id)).ToList()) _locked.Remove(n.Id); // Never written in.
        foreach (var n in _locked.Values.Where(n => !n.IsSealed)) n.Replace(Shell(n));
        CryptographicOperations.ZeroMemory(_vaultKey);
        _vaultPhotos!.Wipe();
        (_vaultKey, _vaultPhotos, Photos.Locked) = (null, null, null);
    }

    // ---- Locking a note -------------------------------------------------------------------------

    /// <summary>
    /// Locks a note. Its history goes, and to other devices it's deleted. False if a photo couldn't be read, or with
    /// <paramref name="syncing"/> hasn't arrived: locking would delete it elsewhere before it got here.
    /// </summary>
    public bool Lock(Note note, bool syncing)
    {
        if (!IsHere(note) || note.IsTrashed || note.IsBlank) return false;
        if (syncing && note.Photos.Any(p => !Photos.Has(p))) return false;
        return Move(note, Photos, _vaultPhotos ?? throw new InvalidOperationException("Locked notes are locked"), json => { json["pinned"] = false; }, () =>
        {
            Run("DELETE FROM items WHERE kind='note' AND id=$id", ("$id", note.Id));
            Run("DELETE FROM versions WHERE note=$id", ("$id", note.Id));
            Put(LockedKind, note.Id, Shell(note));
        }, () => { _notes.Remove(note.Id); _locked[note.Id] = note; });
    }

    /// <summary>Makes a locked note an ordinary one again, which brings it back on other devices. False if a photo couldn't be read.</summary>
    public bool Unlock(Note note)
    {
        if (note.IsSealed || _locked.GetValueOrDefault(note.Id) != note || _vaultPhotos == null) return false;
        return Move(note, _vaultPhotos, Photos, json => json["labels"] = new JsonArray([.. note.LabelIds.Where(_labels.ContainsKey).Select(l => (JsonNode)l)]), () =>
        {
            Run("DELETE FROM items WHERE kind='locked' AND id=$id", ("$id", note.Id));
            note.ChangedAt = Math.Max(note.ChangedAt, Revive(note.Id));
            Put(NoteKind, note.Id, note.Json);
        }, () => { _locked.Remove(note.Id); _notes[note.Id] = note; });
    }

    private bool Move(Note note, PhotoStore from, PhotoStore to, Action<JsonObject> change, Action write, Action then)
    {
        // The photos get new names, so a copy that's still on another device isn't taken for this one.
        var (was, copies) = (note.Photos, new List<string>());
        foreach (var name in was)
        {
            if (!from.Has(name)) { copies.Add(name); continue; } // Already gone.
            if (from.Read(name) is not { } image) { foreach (var c in copies.Where(to.Has)) to.Delete(c); return false; }
            var copy = name[..^36] + SyncId.New();
            to.Save(copy, image);
            copies.Add(copy);
        }
        var (before, dirty) = ((JsonObject)note.Json.DeepClone(), note.Dirty);
        try
        {
            InTransaction(() =>
            {
                change(note.Json);
                if (copies.Count > 0) note.Json["photos"] = new JsonArray([.. copies.Select(p => (JsonNode)p)]);
                note.ChangedAt = Math.Max(Now, note.ChangedAt + 1);
                write();
            });
        }
        catch { note.Replace(before); note.Dirty = dirty; foreach (var c in copies.Except(was)) to.Delete(c); throw; }
        then();
        note.Dirty = false;
        _stored.Add(note.Id); // While it's locked, this is what keeps sync from touching it.
        foreach (var p in was.Except(copies)) from.Delete(p);
        try { Run("PRAGMA wal_checkpoint(TRUNCATE)"); } catch (Microsoft.Data.Sqlite.SqliteException) { /* What it said leaves the file a little later. */ }
        Changed?.Invoke();
        return true;
    }

    /// <summary>A new note that's locked from the start.</summary>
    public Note CreateLocked(bool checklist = false)
    {
        if (!IsVaultOpen) throw new InvalidOperationException("Locked notes are locked");
        var note = Create(checklist);
        _notes.Remove(note.Id);
        return _locked[note.Id] = note;
    }

    /// <summary>Saves a new photo for a note, and returns its name.</summary>
    public string AddPhoto(Note note, byte[] image, bool sketch = false) =>
        (!IsLocked(note) ? Photos : _vaultPhotos ?? throw new StoreException("Locked notes are locked")).Add(image, sketch);

    public bool IsLocked(Note note) => _locked.GetValueOrDefault(note.Id) == note;

    /// <summary>Locked notes that other devices should take as deleted, and when they were locked or last changed.</summary>
    internal IEnumerable<(string Id, long At)> LockedIds => _locked.Values.Where(n => _stored.Contains(n.Id)).Select(n => (n.Id, n.ChangedAt));

    // ---- How they're kept -------------------------------------------------------------------------

    /// <summary>What's kept of a locked note: everything in it sealed, and outside that only what its reminder needs.</summary>
    private JsonObject Shell(Note note)
    {
        if (note.IsSealed) return (JsonObject)note.Json.DeepClone();
        return new()
        {
            ["syncId"] = note.Id, ["reminderAt"] = note.ReminderAt, ["repeat"] = note.Repeat, ["changedAt"] = note.ChangedAt,
            [Sealed] = Convert.ToBase64String(SealWith(_vaultKey!, Encoding.UTF8.GetBytes(note.Json.ToJsonString()), "locked-note/" + note.Id)),
        };
    }

    private JsonObject Unlocked(Note shell)
    {
        var json = JsonNode.Parse(UnsealWith(_vaultKey!, Convert.FromBase64String(Note.Str(shell.Json, Sealed)), "locked-note/" + shell.Id)) as JsonObject ?? throw new CryptographicException("Not a note");
        // A reminder can have moved on since.
        foreach (var key in (string[])["reminderAt", "repeat", "changedAt"]) json[key] = shell.Json[key]?.DeepClone();
        return json;
    }

    private static byte[] WrapKey(byte[] secret, byte[] salt, string how) => HKDF.DeriveKey(HashAlgorithmName.SHA256, secret, 32, salt, Encoding.UTF8.GetBytes("neatly-locked-" + how));

    private static string Wrap(byte[] key, byte[] secret, string how)
    {
        var salt = RandomNumberGenerator.GetBytes(16);
        return Convert.ToBase64String([.. salt, .. SealWith(WrapKey(secret, salt, how), key, how)]);
    }

    private static byte[]? Unwrap(string wrapped, byte[] secret, string how)
    {
        try { return Convert.FromBase64String(wrapped) is { Length: > 16 } d && UnsealWith(WrapKey(secret, d[..16], how), d[16..], how) is { Length: 32 } key ? key : null; }
        catch (Exception e) when (e is CryptographicException or FormatException) { return null; }
    }

    private const string CodeLetters = "ABCDEFGHJKMNPQRSTVWXYZ0123456789"; // Without I, L, O and U, which are easily misread.

    private static string NewCode() => string.Join('-', RandomNumberGenerator.GetString(CodeLetters, 25).Chunk(5).Select(c => new string(c)));

    /// <summary>The code as it was made, however it's typed, or null if it can't be one.</summary>
    private static byte[]? CodeBytes(string typed)
    {
        var letters = new string([.. typed.ToUpperInvariant().Select(c => c switch { 'O' => '0', 'I' or 'L' => '1', _ => c }).Where(c => c is not ('-' or ' ' or '\t' or '\r' or '\n'))]);
        return letters.Length == 25 && letters.All(CodeLetters.Contains) ? Encoding.UTF8.GetBytes(letters) : null;
    }
}
