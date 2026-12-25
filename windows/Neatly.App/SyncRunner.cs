using System.Reflection;
using Microsoft.UI.Xaml;
using Neatly.Core;
using Neatly.Core.Sync;

namespace NeatlyApp;

/// <summary>
/// Decides when to sync, through a folder that an app such as Syncthing copies between devices.
/// <see cref="Syncer"/> does the work: here, what touches the notes runs on the window's thread and what
/// touches the folder doesn't.
/// </summary>
internal sealed class SyncRunner
{
    private const string FolderKey = "syncFolder", LastKey = "syncedAt";

    private readonly MainWindow _window;
    private readonly NoteStore _store;
    private readonly Preferences _prefs;
    private readonly DispatcherTimer _soon = new(), _often = new() { Interval = TimeSpan.FromMinutes(5) }, _slow = new() { Interval = TimeSpan.FromMilliseconds(600) };
    private readonly CancellationTokenSource _closing = new();
    private FileSystemWatcher? _watcher;
    private Syncer? _syncer;
    private Task? _background;
    private bool _busy, _again, _merging, _changed;

    public bool On => _syncer != null;
    public string Folder => _prefs.Text(FolderKey) ?? "";
    /// <summary>A sync has been going long enough to mention.</summary>
    public bool Running { get; private set; }
    public DateTimeOffset? LastAt => long.TryParse(_prefs.Text(LastKey), out var at) ? DateTimeOffset.FromUnixTimeMilliseconds(at) : null;
    /// <summary>Syncing has stopped until the person decides something.</summary>
    public SyncProblem? Problem { get; private set; }
    /// <summary>The last sync didn't finish. It's tried again by itself.</summary>
    public bool Failed { get; private set; }
    public SyncReport? Report { get; private set; }
    public event Action? StateChanged;

    public SyncRunner(MainWindow window, NoteStore store, Preferences prefs)
    {
        (_window, _store, _prefs) = (window, store, prefs);
        _soon.Tick += (_, _) => { _soon.Stop(); _ = Run(); };
        _often.Tick += (_, _) => _ = Run();
        _slow.Tick += (_, _) => { _slow.Stop(); Running = true; StateChanged?.Invoke(); };
        _store.Changed += () => { if (!_merging && On) { _changed = true; Soon(5); } };
        if (Folder.Length > 0) Use(Syncer.Resume(_store, new DiskFolder(Folder), Version));
    }

    private static string Version => Assembly.GetExecutingAssembly().GetName().Version?.ToString(2) ?? "?";

    private void Use(Syncer? syncer)
    {
        _syncer = syncer;
        if (syncer == null) return;
        syncer.IsHeld = n => n == _window.OpenNote && n.Dirty;
        Watch();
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
        try
        {
            var mine = _syncer!.DeviceId;
            _watcher = new FileSystemWatcher(Folder) { IncludeSubdirectories = true, InternalBufferSize = 64 * 1024 };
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

    public static Task<Found> Look(string path) => Task.Run(() =>
    {
        var folder = new DiskFolder(path);
        return Syncer.KeysIn(folder).Count > 0 ? Found.Notes : folder.Folders().Any(f => SyncId.Clean(f) == f) ? Found.StillCopying : Found.Nothing;
    });

    /// <summary>Starts syncing in a folder with no notes yet, or joins the devices already there.</summary>
    public async Task TurnOn(string path, string password, bool join)
    {
        var folder = new DiskFolder(path);
        var key = await Task.Run(() => join ? Syncer.OpenKey(folder, password) : Syncer.NewKey(folder, password)) ?? throw new IOException("The other device's files have gone from that folder.");
        _window.SaveNow();
        var syncer = Syncer.TurnOn(_store, folder, key, Environment.MachineName, Version);
        _prefs.SetText(FolderKey, path); _prefs.SetText(LastKey, null); _prefs.Save();
        (Problem, Failed, Report) = (null, false, null);
        Use(syncer);
        StateChanged?.Invoke();
        _ = Run();
    }

    /// <summary>Stops syncing. Notes stay on every device, and this one's files stay in the folder for the others.</summary>
    public async Task TurnOff()
    {
        await Idle();
        _syncer?.Stop();
        _syncer = null;
        _watcher?.Dispose(); _watcher = null;
        _soon.Stop(); _often.Stop();
        _prefs.SetText(FolderKey, null); _prefs.SetText(LastKey, null); _prefs.Save();
        (Problem, Failed, Report) = (null, false, null);
        StateChanged?.Invoke();
    }

    /// <summary>Points sync at the folder again after it was moved.</summary>
    public async Task ChangeFolder(string path)
    {
        await Idle();
        _prefs.SetText(FolderKey, path); _prefs.Save();
        Problem = null;
        Use(Syncer.Resume(_store, new DiskFolder(path), Version));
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
        var (syncer, folder) = (_syncer!, new DiskFolder(Folder));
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
        _busy = true; _soon.Stop(); _slow.Start();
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
            (Problem, Failed, Report) = (null, false, changes.Report);
        }
        catch (OperationCanceledException) { }
        catch (SyncStoppedException e) { Problem = e.Problem; }
        catch (Exception e) when (MainWindow.IsStorageError(e)) { Failed = _changed = true; if (!_closing.IsCancellationRequested) Soon(30); }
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
            var syncer = Syncer.Resume(_store, new DiskFolder(Folder), Version)!;
            syncer.TakeChanges();
            var changes = syncer.Merge(syncer.Read());
            try { syncer.Write(changes); } finally { syncer.Finish(changes); }
            syncer.Photos(changes, limit.Token);
        }
        catch (Exception e) when (e is SyncStoppedException or OperationCanceledException || MainWindow.IsStorageError(e)) { /* The next start carries on. */ }
    }
}
