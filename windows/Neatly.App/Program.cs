using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;

namespace NeatlyApp;

internal static class Program
{
    /// <summary>Reminders that go off while Neatly is closed come through here, and so do their buttons. Those don't need a window.</summary>
    [STAThread]
    private static void Main(string[] args)
    {
        WinRT.ComWrappersSupport.InitializeComWrappers();
        var (folder, rest) = NotesFolder(args);
        if (rest is ["--remind"]) Away.Run(folder, null);
        else if (rest is [var text] && Link.In(text) is { Action: not Link.Open } link) Away.Run(folder, link);
        else Application.Start(start =>
        {
            SynchronizationContext.SetSynchronizationContext(new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread()));
            new App();
        });
    }

    public static readonly string UsualFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Neatly");

    /// <summary>Where the notes are, and the rest of the command line. --data keeps test notes away from real ones.</summary>
    public static (string Folder, string[] Args) NotesFolder(string[] args) => args is ["--data", var other, .. var rest] ? (Path.GetFullPath(other), rest) : (UsualFolder, args);

    /// <summary>The same for every copy of the app that uses these notes.</summary>
    public static string KeyOf(string folder) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(folder.ToUpperInvariant())));
}
