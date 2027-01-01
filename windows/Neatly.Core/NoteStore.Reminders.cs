using System.Text.Json.Nodes;

namespace Neatly.Core;

/// <summary>A reminder to show. <paramref name="At"/> is when it was meant to go off, which has passed if the PC was off then.</summary>
public sealed record DueReminder(Note Note, long At);

/// <summary>
/// Which reminders are still to go off on this PC. The time itself belongs to the note and syncs. This doesn't:
/// it's how a reminder that came due while the PC was off is told from one that has been shown already.
/// </summary>
public sealed partial class NoteStore
{
    private const string ReminderKind = "reminder";

    /// <summary>When a note's reminder goes off, and when one that was snoozed comes back.</summary>
    private sealed record Waiting(long? At, long? Again);
    private readonly Dictionary<string, Waiting> _waiting = [];

    private void SetWaiting(string id, long? at, long? again)
    {
        var was = _waiting.GetValueOrDefault(id);
        if ((was?.At, was?.Again) == (at, again)) return;
        InTransaction(() =>
        {
            _undo.Add(() => { if (was != null) _waiting[id] = was; else _waiting.Remove(id); });
            if (at == null && again == null)
            {
                _waiting.Remove(id);
                Run("DELETE FROM items WHERE kind='reminder' AND id=$id", ("$id", id));
            }
            else
            {
                _waiting[id] = new(at, again);
                Put(ReminderKind, id, new JsonObject { ["at"] = at, ["again"] = again });
            }
        });
    }

    /// <summary>Notes with a reminder, soonest first.</summary>
    public IEnumerable<Note> WithReminders => _notes.Values.Where(n => n.ReminderAt != null && !n.IsTrashed).OrderBy(n => n.ReminderAt);

    /// <summary>Sets when to be reminded, or with null, not to be.</summary>
    public void SetReminder(Note note, long? at, string repeat = Repeats.None) => Change([note], n => { n.ReminderAt = at; n.Repeat = at == null ? Repeats.None : Repeats.Clean(repeat); });

    /// <summary>Gets ready for the reminders there are now. Call it after anything that may have changed them.</summary>
    public void ExpectReminders(long? now = null) => InTransaction(() =>
    {
        var time = now ?? Now;
        foreach (var n in _notes.Values.Where(n => n.ReminderAt != null && !n.IsTrashed && _stored.Contains(n.Id)).ToList())
        {
            var was = _waiting.GetValueOrDefault(n.Id);
            // One that had already passed when it got here, such as from a backup, has gone off somewhere else.
            if (n.ReminderAt <= time && was?.At != n.ReminderAt && Repeats.Next(n.Repeat, n.ReminderAt!.Value, time) is { } next) Change([n], x => x.ReminderAt = next);
            SetWaiting(n.Id, n.ReminderAt > time || was?.At == n.ReminderAt ? n.ReminderAt : null, n.Repeat == Repeats.None ? null : was?.Again);
        }
        foreach (var id in _waiting.Keys.Where(id => !_notes.TryGetValue(id, out var n) || n.ReminderAt == null || n.IsTrashed).ToList()) SetWaiting(id, null, null);
    });

    /// <summary>When the next one goes off, which may have passed, or null if there are none.</summary>
    public long? NextReminder => _waiting.Values.Select(w => w.At is { } a && w.Again is { } b ? Math.Min(a, b) : w.At ?? w.Again).Min();

    /// <summary>The reminders to show now. Each is due until <see cref="WentOff"/>, so none is lost if showing it fails.</summary>
    public IReadOnlyList<DueReminder> DueReminders(long? now = null)
    {
        ExpectReminders(now);
        return [.. _waiting.Where(w => w.Value.At <= (now ?? Now) || w.Value.Again <= (now ?? Now))
            .Select(w => new DueReminder(_notes[w.Key], w.Value.At <= (now ?? Now) ? w.Value.At!.Value : w.Value.Again!.Value)).OrderBy(d => d.At)];
    }

    /// <summary>It's been shown. One that repeats moves on to its next time.</summary>
    public void WentOff(Note note, long? now = null)
    {
        if (!_waiting.TryGetValue(note.Id, out var w)) return;
        var time = now ?? Now;
        InTransaction(() =>
        {
            long? at = w.At, again = w.Again <= time ? null : w.Again;
            if (at <= time)
            {
                at = Repeats.Next(note.Repeat, at.Value, time);
                if (at != null) Change([note], n => n.ReminderAt = at);
            }
            SetWaiting(note.Id, at, again);
        });
    }

    /// <summary>Shows it again later. One that repeats keeps its own times, so "every day at 9" stays at 9.</summary>
    public void SnoozeReminder(Note note, long until)
    {
        if (note.IsTrashed || note.ReminderAt == null) return;
        if (note.Repeat == Repeats.None) SetReminder(note, until);
        else SetWaiting(note.Id, _waiting.GetValueOrDefault(note.Id)?.At, until);
    }

    /// <summary>One that repeats already points at its next time. Otherwise it's finished.</summary>
    public void FinishReminder(Note note)
    {
        if (note.Repeat == Repeats.None) SetReminder(note, null);
    }
}
