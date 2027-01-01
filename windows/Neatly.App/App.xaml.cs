using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.Windows.AppLifecycle;

namespace NeatlyApp;

public partial class App : Application
{
    private MainWindow? _window;

    public App() => InitializeComponent();

    [DllImport("user32.dll")] private static extern int AllowSetForegroundWindow(uint process);

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Neatly");
        var cli = Environment.GetCommandLineArgs()[1..];
        // Keep test notes away from real ones: --data <folder>
        if (cli is ["--data", var other, .. var rest]) (folder, cli) = (Path.GetFullPath(other), rest);
#if DEBUG
        if (cli is ["--check", "google", var results]) { await GoogleCheck.Run(w => _window = w, results); return; }
        if (cli is ["--check", "sync", var log]) { await SyncCheck.Run(w => _window = w, log); return; }
        if (cli is ["--pictures", var to, .. var part]) { await Pictures.Run(w => _window = w, to, part is [var one] ? one : "all"); return; }
        if (cli is ["--check", var file, var report, .. var only]) { await WindowCheck.Run(w => _window = w, file, report, only.FirstOrDefault() ?? ""); return; }
#endif
        // Opening the app again shows the window that's already open.
        var main = AppInstance.FindOrRegisterForKey(Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(folder.ToUpperInvariant()))));
        if (!main.IsCurrent)
        {
            _ = AllowSetForegroundWindow(main.ProcessId);
            await main.RedirectActivationToAsync(AppInstance.GetCurrent().GetActivatedEventArgs());
            Environment.Exit(0);
            return;
        }
        _window = new MainWindow(folder);
        main.Activated += (_, _) => _window.DispatcherQueue.TryEnqueue(_window.ComeForward);
        _window.Activate();
        if (cli.Length > 0 && File.Exists(cli[0])) await _window.RestoreBackup(cli[0]);
    }
}
