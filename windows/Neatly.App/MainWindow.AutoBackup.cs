using System.Security.Cryptography;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>Backups that make themselves while Neatly is open, as Android's do: locked with a password, in a folder you choose.</summary>
public sealed partial class MainWindow
{
    private readonly DispatcherTimer _backupTimer = new() { Interval = TimeSpan.FromSeconds(20) };
    private bool _backingUp;

    private void StartBackups()
    {
        _backupTimer.Tick += async (_, _) =>
        {
            _backupTimer.Interval = TimeSpan.FromMinutes(20);
            if (BackupFolder.IsDue(_settings.BackupEvery, _settings.BackedUpAt, DateTimeOffset.Now)) await BackUpNow(asked: false);
        };
        _backupTimer.Start();
    }

    /// <summary>Turns automatic backups on, asking for whatever they still need. False if that was cancelled.</summary>
    internal async Task<bool> SetBackups(int every)
    {
        if (every > 0 && _settings.BackupTo == null && !await PickBackupFolder()) return false;
        if (every > 0 && !_settings.HasBackupPassword && !await PickBackupPassword()) return false;
        _settings.BackupEvery = every;
        if (BackupFolder.IsDue(every, _settings.BackedUpAt, DateTimeOffset.Now)) await BackUpNow(asked: false);
        return true;
    }

    internal async Task<bool> PickBackupFolder()
    {
        if (await new FolderPicker(AppWindow.Id).PickSingleFolderAsync() is not { } folder) return false;
        _settings.BackupTo = folder.Path;
        return true;
    }

    internal async Task<bool> PickBackupPassword()
    {
        if (await AskPassword("Choose a password for automatic backups. You'll need it to restore one, and nobody can look it up for you.", "Save", 8) is not { } password) return false;
        _settings.SetBackupPassword(password);
        return true;
    }

    /// <summary>Makes one now. Says how it went if you <paramref name="asked"/>, and otherwise only if it has just stopped working.</summary>
    internal async Task<bool> BackUpNow(bool asked)
    {
        if (_backingUp || _settings.BackupTo is not { } folder) return false;
        _backingUp = true;
        var before = _settings.BackupProblem;
        try
        {
            SaveNow();
            var backup = Store.Export();
            if (backup.Notes.Count == 0) { if (asked) Say("There's nothing to back up yet"); return false; } // An empty one would push out a good one.
            var password = _settings.BackupPassword();
            await Task.Run(() => BackupFolder.Write(folder, backup.Save(password), DateTime.Now));
            (_settings.BackedUpAt, _settings.BackupProblem) = (DateTimeOffset.Now, null);
            if (asked) Say(backup.Notes.Count == 1 ? "1 note backed up" : $"{backup.Notes.Count} notes backed up");
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or CryptographicException)
        {
            _settings.BackupProblem = e is CryptographicException ? "the password has to be set again" : e is DirectoryNotFoundException ? "its folder isn't there" : e.Message;
            if (asked || before == null) Say("Couldn't back up: " + _settings.BackupProblem, asked ? null : () => ShowSettings(true), "Settings");
            return false;
        }
        finally
        {
            _backingUp = false;
            if (_page == Options) Options.Update();
        }
    }
}
