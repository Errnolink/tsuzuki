using Microsoft.UI.Xaml;

namespace Tsuzuki.App;

public partial class App : Application
{
    public App()
    {
        InitializeComponent();
        AppSettings.SaveFailed += e => Log.Error("settings-save", e);
        Services.Settings = AppSettings.Load(DevHarness.ResolvePaths().Settings);
#if TSUZUKI_DEV
        Dev.SampleLibrary.ApplyDefaults(Services.Settings);
#endif
        Tsuzuki.Core.Library.ChapterGrouping.PreferredFor = id => Services.Settings.PreferredGroups.TryGetValue(id, out var group) ? group : null;
#if TSUZUKI_DEV
        DevHarness.ApplyThemeOverride();
#endif
        if (Services.Settings.Theme != ThemeChoice.System)
        {
            RequestedTheme = Services.Settings.Theme == ThemeChoice.Light ? ApplicationTheme.Light : ApplicationTheme.Dark;
        }
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            if (e.ExceptionObject is Exception fatal)
            {
                Log.Error("fatal", fatal);
            }
            Log.Trail("fatal " + (e.ExceptionObject as Exception)?.GetType().Name);
        };
        UnhandledException += (_, e) =>
        {
            Log.Error("unhandled", e.Exception);
            Log.Trail("unhandled " + e.Exception.GetType().Name);
            e.Handled = true;
        };
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            Log.Error("unobserved", e.Exception);
            e.SetObserved();
        };
    }

    public static MainWindow MainWindow { get; private set; } = null!;


    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        Design.StyleHost.Install();
        MainWindow = new MainWindow();
        Program.PublishWindowHandle(WinRT.Interop.WindowNative.GetWindowHandle(MainWindow));
#if TSUZUKI_DEV
        if (DevHarness.Current is { RenderOutput: not null })
        {
            Dev.RenderRun.ShowOffScreen(MainWindow);
        }
        else
#endif
        if (!Environment.GetCommandLineArgs().Contains("--background", StringComparer.OrdinalIgnoreCase))
        {
            MainWindow.Activate();
        }
        await Log.Guard("startup", () => AppHost.StartAsync(MainWindow));
    }
}
