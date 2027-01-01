using System.Reflection;
using Microsoft.UI.Xaml;
using Neatly.Core;
using Neatly.Core.Sync;

namespace NeatlyApp;

/// <summary>
/// Decides when to sync, through Google Drive or a folder that an app such as Syncthing copies between devices.
/// <see cref="Syncer"/> does the work: here, what touches the notes runs on the window's thread and what
/// touches the folder doesn't.
/// </summary>
internal sealed class SyncRunner
{
    private const string LastKey = "syncedAt";

    private readonly MainWindow _window;
    private readonly NoteStore _store;
    private readonly Preferences _prefs;
    private readonly DispatcherTimer _soon = new(), _often = new(), _slow = new() { Interval = TimeSpan.FromMilliseconds(600) };
    private readonly CancellationTokenSource _closing = new();
    private FileSystemWatcher? _watcher;
    private Syncer? _syncer;
    private SyncPlace? _place;
    private DateTime _looked;
    private Task? _background;
    private bool _busy, _again, _merging, _changed;

    public bool On => _syncer != null;
    /// <summary>The folder's path, or the Google account's email address.</summary>
    public string Place => _place?.Name ?? "";
    public bool UsesGoogle => _place?.IsGoogle == true;
    /// <summary>A sync has been going long enough to mention.</summary>
    public bool Running { get; private set; }
    public DateTimeOffset? LastAt => long.TryParse(_prefs.Text(LastKey), out var at) ? DateTimeOffset.FromUnixTimeMilliseconds(at) : null;
    /// <summary>Syncing has stopped until the person decides something.</summary>
    public SyncProblem? Problem { get; private set; }
    /// <summary>The last sync didn't finish. It's tried again by itself.</summary>
    public bool Failed { get; private set; }
    /// <summary>It didn't finish because Google can't be reached.</summary>
    public bool Offline { get; private set; }
    public SyncReport? Report { get; private set; }
    public event Action? StateChanged;

    public SyncRunner(MainWindow window, NoteStore store, Preferences prefs)
    {
        (_window, _store, _prefs) = (window, store, prefs);
        _soon.Tick += (_, _) => { _soon.Stop(); _ = Run(); };
        _often.Tick += (_, _) => _ = Run();
        _slow.Tick += (_, _) => { _slow.Stop(); Running = true; StateChanged?.Invoke(); };
        _store.Changed += () => { if (!_merging && On) { _changed = true; Soon(5); } };
        // Nothing says when Google Drive has something new, so look when the person comes back.
        _window.Activated += (_, e) => { if (UsesGoogle && e.WindowActivationState != WindowActivationState.Deactivated && DateTime.UtcNow - _looked > TimeSpan.FromSeconds(10)) Soon(0.2); };
        if (SyncPlace.Load(_prefs) is { } place) Use(place, Syncer.Resume(_store, place.Files, Version));
    }

    private static string Version => Assembly.GetExecutingAssembly().GetName().Version?.ToString(2) ?? "?";

    private void Use(SyncPlace place, Syncer? syncer)
    {
        (_place, _syncer) = (place, syncer);
        if (syncer == null) return;
        place.StopWith(_closing.Token);
        syncer.IsHeld = n => n.Dirty && (n == _window.OpenNote || _window.Smalls.Any(s => s.Note == n));
        Watch();
        _often.Interval = UsesGoogle ? TimeSpan.FromSeconds(30) : TimeSpan.FromMinutes(5);
        _often.Start();
    }

    private void Soon(double seconds)
    {
        if (!On || _closing.IsCancellationRequested) return;
        _soon.Interval = TimeSpan.FromSeconds(seconds);
        _soon.Stop(); _soon.Start();
    }

    private void Watch()
    {
        _watcher?.Dispose();
        _watcher = null;
        if (UsesGoogle) return;
        try
        {
            var mine = _syncer!.DeviceId;
            _watcher = new FileSystemWatcher(Place) { IncludeSubdirectories = true, InternalBufferSize = 64 * 1024 };
            void Look(object _, FileSystemEventArgs e)
            {
                // Other devices' files, once they're whole: Syncthing copies to a temporary name first.
                if (!e.Name!.StartsWith(mine, StringComparison.OrdinalIgnoreCase) && e.Name.EndsWith(".nsync", StringComparison.Ordinal)) _window.DispatcherQueue.TryEnqueue(() => Soon(2));
            }
            _watcher.Created += Look; _watcher.Changed += Look; _watcher.Deleted += Look; _watcher.Renamed += Look;
            _watcher.Error += (_, _) => _window.DispatcherQueue.TryEnqueue(() => { if (On) { Watch(); Soon(2); } });
            _watcher.EnableRaisingEvents = true;
        }
        catch (Exception e) when (e is ArgumentException or IOException or UnauthorizedAccessException) { _watcher?.Dispose(); _watcher = null; } // The folder isn't there. The next sync says so.
    }

    // ---- Turning it on and off ---------------------------------------------------------------

    public enum Found { /** <summary>Nothing's synced here yet.</summary> */ Nothing, Notes, /** <summary>Another device's files are here, but not all of them.</summary> */ StillCopying }

    public static Task<Found> Look(SyncPlace place) => Task.Run(() =>
    {
        var folder = place.Files;
        return Syncer.KeysIn(folder).Count > 0 ? Found.Notes : folder.Folders().Any(f => SyncId.Clean(f) == f) ? Found.StillCopying : Found.Nothing;
    });

    /// <summary>Starts syncing in a place with no notes yet, or joins the devices already there.</summary>
    public async Task TurnOn(SyncPlace place, string password, bool join)
    {
        var folder = place.Files;
        var key = await Task.Run(() => join ? Syncer.OpenKey(folder, password) : Syncer.NewKey(folder, password)) ?? throw new IOException("The other device's files have gone.");
        _window.SaveNow();
        var syncer = Syncer.TurnOn(_store, folder, key, Environment.MachineName, Version);
        place.Save(_prefs); _prefs.SetText(LastKey, null); _prefs.Save();
        (Problem, Failed, Offline, Report) = (null, false, false, null);
        Use(place, syncer);
        StateChanged?.Invoke();
        _ = Run();
    }

    /// <summary>Stops syncing. Notes stay on every device, and this one's files stay where they are for the others.</summary>
    public async Task TurnOff()
    {
        await Idle();
        _syncer?.Stop();
        (_syncer, _place) = (null, null);
        _watcher?.Dispose(); _watcher = null;
        _soon.Stop(); _often.Stop();
        SyncPlace.Forget(_prefs); _prefs.SetText(LastKey, null); _prefs.Save();
        (Problem, Failed, Offline, Report) = (null, false, false, null);
        StateChanged?.Invoke();
    }

    /// <summary>Points sync at the folder again after it was moved, or at the Google account after signing in again.</summary>
    public async Task ChangeFolder(SyncPlace place)
    {
        await Idle();
        place.Save(_prefs); _prefs.Save();
        Problem = null;
        Use(place, Syncer.Resume(_store, place.Files, Version));
        await Run();
    }

    public async Task ChangePassword(string password)
    {
        var syncer = _syncer!;
        var locked = await Task.Run(() => syncer.LockKey(password));
        await Idle();
        syncer.UsePassword(locked);
        await Run();
    }

    /// <summary>After <see cref="SyncProblem.TwoKeys"/>: takes the key of the devices this one should have joined.</summary>
    public async Task JoinOthers(string password)
    {
        var (syncer, folder) = (_syncer!, _place!.Files);
        var key = await Task.Run(() => Syncer.OpenKey(folder, password, except: syncer.KeyId));
        await Idle();
        if (key != null) syncer.UseKey(key);
        await Run();
    }

    /// <summary>After <see cref="SyncProblem.OwnFilesMissing"/>: puts this device's files back.</summary>
    public async Task WriteAgain() { await Idle(); _syncer!.WriteAllAgain(); await Run(); }

    public async Task RemoveDevice(string id)
    {
        await Idle();
        await Run();
        if (Problem != null || Failed) throw new IOException("Neatly couldn't sync first, so the device wasn't removed.");
        var syncer = _syncer!;
        await Task.Run(() => syncer.RemoveDevice(id));
        await Run();
    }

    private async Task Idle() { while (_busy) await Task.Delay(50); }

    // ---- Syncing -----------------------------------------------------------------------------

    private async Task<T> Background<T>(Func<T> work)
    {
        var task = Task.Run(work);
        _background = task;
        return await task;
    }

    public async Task Run()
    {
        if (_syncer is not { } syncer || _closing.IsCancellationRequested) return;
        if (_busy) { _again = true; return; }
        _busy = true; _soon.Stop(); _slow.Start(); _looked = DateTime.UtcNow;
        try
        {
            if (_watcher == null) Watch();
            _window.SaveNow();
            _soon.Stop(); // Saving asked for a sync, and this is it.
            _changed = false;
            syncer.TakeChanges();
            var scan = await Background(() => syncer.Read());
            if (_closing.IsCancellationRequested) return;
            _window.SaveNow();
            Syncer.Changes changes = null!;
            _merging = true;
            try { _window.WhileMerging(() => { changes = syncer.Merge(scan); return changes.Report; }); } finally { _merging = false; }
            try { await Background(() => { syncer.Write(changes); return 0; }); }
            finally { if (!_closing.IsCancellationRequested) syncer.Finish(changes); }
            if (_closing.IsCancellationRequested) return;
            var arrived = await Background(() => syncer.Photos(changes, _closing.Token));
            if (_closing.IsCancellationRequested) return;
            _window.PhotosArrived(arrived);
            _prefs.SetText(LastKey, DateTimeOffset.Now.ToUnixTimeMilliseconds().ToString()); _prefs.Save();
            (Problem, Failed, Offline, Report) = (null, false, false, changes.Report);
        }
        catch (OperationCanceledException) { }
        catch (SyncStoppedException e) { Problem = e.Problem; }
        catch (Exception e) when (e is UnreachableException || MainWindow.IsStorageError(e)) { Failed = _changed = true; Offline = e is UnreachableException; if (!_closing.IsCancellationRequested) Soon(30); }
        finally
        {
            _busy = false; _slow.Stop();
            Running = false;
            if (!_closing.IsCancellationRequested)
            {
                StateChanged?.Invoke();
                if (_again) { _again = false; Soon(1); }
            }
        }
    }

    /// <summary>
    /// Stops, first writing changes that are still waiting. Nothing else can use the notes meanwhile, so
    /// the window should be hidden by now.
    /// </summary>
    public void Close()
    {
        _soon.Stop(); _often.Stop(); _slow.Stop();
        _watcher?.Dispose();
        _closing.Cancel();
        if (!On || !_changed && !_busy) return;
        try
        {
            if (_background != null && !_background.Wait(TimeSpan.FromSeconds(10))) return;
        }
        catch (AggregateException) { /* It was stopped, or failed. Try afresh. */ }
        try
        {
            using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            All(_store, _place!, limit.Token, photos: true);
        }
        catch (Exception e) when (IsSyncError(e)) { /* The next start carries on. */ }
    }

    private static bool IsSyncError(Exception e) => e is SyncStoppedException or UnreachableException or OperationCanceledException || MainWindow.IsStorageError(e);

    private static void All(NoteStore store, SyncPlace place, CancellationToken stop, bool photos)
    {
        place.StopWith(stop);
        if (Syncer.Resume(store, place.Files, Version) is not { } syncer) return;
        syncer.TakeChanges();
        var changes = syncer.Merge(syncer.Read());
        try { syncer.Write(changes); } finally { syncer.Finish(changes); }
        if (photos) syncer.Photos(changes, stop);
    }

    /// <summary>Syncs once without a window, if syncing is on, giving up after a while. The photos wait for the window.</summary>
    public static void Once(NoteStore store, Preferences prefs, TimeSpan most, CancellationToken stop)
    {
        if (SyncPlace.Load(prefs) is not { } place) return;
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(stop);
        limit.CancelAfter(most);
        try { All(store, place, limit.Token, photos: false); }
        catch (Exception e) when (IsSyncError(e)) { /* The window carries on, and says if something's wrong. */ }
    }
}
