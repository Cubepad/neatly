using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>Backups, in the same format as the Android app's.</summary>
public sealed partial class MainWindow
{
    internal async Task PickBackup()
    {
        var picker = new FileOpenPicker(AppWindow.Id) { FileTypeFilter = { ".neatly", ".json" } };
        if (await picker.PickSingleFileAsync() is { } file) await RestoreBackup(file.Path);
    }

    /// <summary>Adds the notes in a backup to the ones here.</summary>
    public async Task RestoreBackup(string path)
    {
        if (_store == null) return;
        try
        {
            var bytes = await File.ReadAllBytesAsync(path);
            string? password = null, wrong = null;
            for (; ; )
            {
                if (BackupCrypto.IsEncrypted(bytes) && (password = await AskPassword("This backup is protected with a password.", "Restore", error: wrong)) == null) return;
                try { Import(await Task.Run(() => Backup.Load(bytes, password))); return; }
                catch (BackupCrypto.WrongPasswordException e) { wrong = e.Message; }
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException) { Tell(InfoBarSeverity.Error, e.Message); }
    }

    internal void Import(Backup backup)
    {
        var open = _note?.Id;
        if (!Leave()) return; // The backup may hold a newer version of the open note.
        var count = 0;
        var done = Try(() => count = Store.Import(backup));
        BuildNav();
        Refresh(afresh: true);
        if (_shown.FirstOrDefault(r => r.Note.Id == open) is { } row) Open(row.Note); else OpenFirst();
        if (done) Say(count switch { 0 => "Everything in this backup is already here", 1 => "1 note restored", _ => $"{count} notes restored" });
    }

    internal async Task SaveBackup()
    {
        SaveNow();
        var picker = new FileSavePicker(AppWindow.Id) { SuggestedFileName = $"Neatly backup {DateTime.Now:yyyy-MM-dd}" };
        picker.FileTypeChoices.Add("Password-protected backup", [".neatly"]);
        picker.FileTypeChoices.Add("Unencrypted backup", [".json"]);
        if (await picker.PickSaveFileAsync() is not { } file) return;
        try
        {
            string? password = null;
            if (Path.GetExtension(file.Path).Equals(".neatly", StringComparison.OrdinalIgnoreCase)
                && (password = await AskPassword("Choose a password for this backup. If you forget it, the backup can't be opened.", "Save", 8)) == null) return;
            var backup = Store.Export();
            await Task.Run(() => Write(backup, file.Path, password));
            Say($"{backup.Notes.Count} notes saved to {Path.GetFileName(file.Path)}");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { Tell(InfoBarSeverity.Error, e.Message); }
    }

    /// <summary>Writes beside the target first, so a failure can't leave a half-written backup.</summary>
    internal static void Write(Backup backup, string path, string? password)
    {
        var temp = path + ".tmp";
        File.WriteAllBytes(temp, backup.Save(password));
        File.Move(temp, path, overwrite: true);
    }

    private async Task<string?> AskPassword(string message, string button, int minLength = 1, string? error = null)
    {
        var box = new PasswordBox { Header = new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap }, Description = error };
        var dialog = new ContentDialog { Title = "Backup password", Content = box, PrimaryButtonText = button, CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary, IsPrimaryButtonEnabled = false };
        box.PasswordChanged += (_, _) => dialog.IsPrimaryButtonEnabled = box.Password.Length >= minLength;
        if (minLength > 1) box.PlaceholderText = $"At least {minLength} characters";
        return await Show(dialog) == ContentDialogResult.Primary ? box.Password : null;
    }
}
