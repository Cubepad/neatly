using Microsoft.UI.Xaml;

namespace NeatlyApp;

public partial class App : Application
{
    private MainWindow? _window;

    public App() => InitializeComponent();

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        _window = new MainWindow();
        _window.Activate();
        var cli = Environment.GetCommandLineArgs();
#if DEBUG
        if (cli is [_, "--check", var file, var report]) { _ = EditorCheck.Run(_window, file, report); return; }
#endif
        if (cli.Length > 1 && File.Exists(cli[1])) _ = _window.OpenAsync(cli[1]);
    }
}
