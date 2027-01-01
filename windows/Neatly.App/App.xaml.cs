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
        var (folder, cli) = Program.NotesFolder(Environment.GetCommandLineArgs()[1..]);
#if DEBUG
        if (cli is ["--check", "google", var results]) { await GoogleCheck.Run(w => _window = w, results); return; }
        if (cli is ["--check", "sync", var log]) { await SyncCheck.Run(w => _window = w, log); return; }
        if (cli is ["--pictures", var to, .. var part]) { await Pictures.Run(w => _window = w, to, part is [var one] ? one : "all"); return; }
        if (cli is ["--check", var file, var report, .. var only]) { await WindowCheck.Run(w => _window = w, file, report, only.FirstOrDefault() ?? ""); return; }
#endif
        // Opening the app again shows the window that's already open.
        var main = AppInstance.FindOrRegisterForKey(Program.KeyOf(folder));
        if (!main.IsCurrent)
        {
            _ = AllowSetForegroundWindow(main.ProcessId);
            await main.RedirectActivationToAsync(AppInstance.GetCurrent().GetActivatedEventArgs());
            Environment.Exit(0);
            return;
        }
        _window = new MainWindow(folder);
        main.Activated += (_, e) =>
        {
            var link = (e.Data as Windows.ApplicationModel.Activation.ILaunchActivatedEventArgs)?.Arguments is { } text ? Link.In(text) : null;
            _window.DispatcherQueue.TryEnqueue(() => { if (link is null or { Action: Link.Open }) _window.ComeForward(); if (link != null) _window.Follow(link); });
        };
        _window.Activate();
        _window.UseQuickKey();
        if (cli.Length > 0 && Link.In(cli[0]) is { } asked) _window.Follow(asked);
        else if (cli.Length > 0 && File.Exists(cli[0])) await _window.RestoreBackup(cli[0]);
    }
}
