using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using Neatly.Core.Sync;

namespace NeatlyApp;

/// <summary>How this copy of Neatly reaches Google.</summary>
internal static class Google
{
    /// <summary>From google-client.json, which isn't in the repository. Without it there's no signing in with Google.</summary>
    public static GoogleClient? Client { get; set; } = Load();
    /// <summary>Each request has its own time limit.</summary>
    public static HttpClient Http { get; set; } = new(new SocketsHttpHandler { ConnectTimeout = TimeSpan.FromSeconds(15), PooledConnectionLifetime = TimeSpan.FromMinutes(10) }) { Timeout = Timeout.InfiniteTimeSpan };
    public static Action<Uri> OpenBrowser { get; set; } = page => Process.Start(new ProcessStartInfo(page.AbsoluteUri) { UseShellExecute = true })?.Dispose();

    private static GoogleClient? Load()
    {
        using var file = typeof(Google).Assembly.GetManifestResourceStream("google-client.json");
        return file == null ? null : GoogleClient.Parse(new StreamReader(file).ReadToEnd());
    }
}

/// <summary>Where the devices leave their files for each other: a folder on this PC, or a Google account.</summary>
internal sealed class SyncPlace
{
    private const string FolderKey = "syncFolder", EmailKey = "syncGoogle", TokenKey = "syncGoogleToken";

    private readonly GoogleAccount? _account;

    /// <summary>The folder's path, or the account's email address.</summary>
    public string Name { get; }
    public bool IsGoogle => _account != null;
    public ISyncFolder Files { get; }

    private SyncPlace(string name, GoogleAccount? account, ISyncFolder files) => (Name, _account, Files) = (name, account, files);

    public static implicit operator SyncPlace(string folder) => new(folder, null, new DiskFolder(folder));

    /// <summary>Asks Google which account it is, so this can take a moment.</summary>
    public static Task<SyncPlace> Of(GoogleAccount account, CancellationToken stop) => Task.Run(() =>
    {
        var files = new DriveFolder(Google.Http, account.Token) { Stop = stop };
        var email = files.Account();
        files.Stop = default; // Only signing in could be cancelled with that.
        return new SyncPlace(email, account, files);
    });

    /// <summary>Gives up on talking to Google when this is cancelled.</summary>
    public void StopWith(CancellationToken stop) { if (Files is DriveFolder d) d.Stop = stop; }

    // ---- Remembering it --------------------------------------------------------------------------

    public static SyncPlace? Load(Preferences prefs)
    {
        if (prefs.Text(FolderKey) is { Length: > 0 } folder) return folder;
        if (prefs.Text(EmailKey) is not { Length: > 0 } email) return null;
        var token = "";
        try { token = Encoding.UTF8.GetString(new WindowsKeyProtector().Unprotect(Convert.FromBase64String(prefs.Text(TokenKey) ?? ""))); }
        catch (Exception e) when (e is FormatException or CryptographicException) { /* It's from another PC. Syncing says to sign in again. */ }
        var account = new GoogleAccount(Google.Http, Google.Client ?? new("", null), token);
        return new(email, account, new DriveFolder(Google.Http, account.Token));
    }

    public static void Forget(Preferences prefs) { foreach (var key in (string[])[FolderKey, EmailKey, TokenKey]) prefs.SetText(key, null); }

    public void Save(Preferences prefs)
    {
        Forget(prefs);
        if (_account == null) { prefs.SetText(FolderKey, Name); return; }
        prefs.SetText(EmailKey, Name);
        prefs.SetText(TokenKey, Convert.ToBase64String(new WindowsKeyProtector().Protect(Encoding.UTF8.GetBytes(_account.RefreshToken))));
    }
}
