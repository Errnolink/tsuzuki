using Microsoft.UI.Dispatching;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Pages;
using Tsuzuki.Core;

namespace Tsuzuki.App;

public sealed class DevHarness
{
    public static DevHarness? Current { get; private set; }

    public string? Instance { get; private init; }
    public AppPaths? Paths { get; private init; }
    public ThemeChoice? Theme { get; private init; }
    public string? Page { get; private init; }
    public long? DetailsId { get; private init; }
    public long? ReaderManga { get; private init; }
    public long? ReaderChapter { get; private init; }
    public int ReaderPage { get; private init; }
    public ReaderMode? Mode { get; private init; }
    public string? Sheet { get; private init; }
    public double? WindowWidth { get; private init; }
    public double? WindowHeight { get; private init; }
    public int? HubPort { get; private init; }
    public string? RenderOutput { get; private init; }
    public string[] RenderOnly { get; private init; } = [];
    public string? BrushesOutput { get; private init; }
    public bool CycleThemeLater { get; private init; }
    public double CycleThemeDelay { get; private init; } = 3;

    private static DispatcherQueueTimer? themeTimer;
    public bool DevHover { get; private init; }

    public static bool Active => Current is not null;

    public static bool HoverForced => Current is { DevHover: true };

    public static void Parse(string[] args)
    {
        if (!DevBuild.Active)
        {
            return;
        }
        string? instance = null, data = null, page = null, sheet = null;
        long? details = null, readerManga = null, readerChapter = null;
        var readerPage = 0;
        ReaderMode? readerMode = null;
        ThemeChoice? theme = null;
        double? width = null, height = null;
        int? hubPort = null;
        string? render = null;
        string[] renderOnly = [];
        var devHover = false;
        string? brushesOutput = null;
        var cycleTheme = false;
        var cycleDelay = 3.0;
        for (var i = 0; i < args.Length; i++)
        {
            var value = i + 1 < args.Length ? args[i + 1] : null;
            switch (args[i])
            {
                case "--instance" when value is not null:
                    instance = value;
                    i++;
                    break;
                case "--data" when value is not null:
                    data = value;
                    i++;
                    break;
                case "--theme" when value is not null && Enum.TryParse(value, true, out ThemeChoice parsed):
                    theme = parsed;
                    i++;
                    break;
                case "--page" when value is "library" or "updates" or "history" or "browse" or "extensions" or "downloads" or "devices" or "settings":
                    page = value;
                    i++;
                    break;
                case "--details" when value is not null && long.TryParse(value, out var mangaId):
                    details = mangaId;
                    i++;
                    break;
                case "--reader" when value is not null:
                    {
                        var parts = value.Split(':');
                        if (parts.Length >= 3
                            && long.TryParse(parts[0], out var m)
                            && long.TryParse(parts[1], out var c)
                            && int.TryParse(parts[2], out var p))
                        {
                            readerManga = m;
                            readerChapter = c;
                            readerPage = Math.Max(0, p);
                            readerMode = parts.Length >= 4 ? ParseMode(parts[3]) : null;
                            i++;
                        }
                        break;
                    }
                case "--sheet" when value is "pair" or "onboarding" or "languages" or "source":
                    sheet = value;
                    i++;
                    break;
                case "--size" when value is not null:
                    {
                        var parts = value.Split('x');
                        if (parts.Length == 2
                            && double.TryParse(parts[0], out var w) && w >= 200
                            && double.TryParse(parts[1], out var ht) && ht >= 200)
                        {
                            width = w;
                            height = ht;
                            i++;
                        }
                        break;
                    }
                case "--hub" when int.TryParse(value, out var port):
                    hubPort = port;
                    i++;
                    break;
                case "--render" when value is not null:
                    render = value;
                    i++;
                    break;
                case "--render-only" when value is not null:
                    renderOnly = value.Split(',');
                    i++;
                    break;
                case "--brushes":
                    brushesOutput = value is not null && !value.StartsWith("--") ? value : null;
                    if (brushesOutput is not null)
                    {
                        i++;
                    }
                    page = "brushes";
                    break;
                case "--cycle-theme-later":
                    cycleTheme = true;
                    if (value is not null && !value.StartsWith("--") && double.TryParse(value, out var cycleSeconds))
                    {
                        cycleDelay = cycleSeconds;
                        i++;
                    }
                    break;
                case "--dev-hover":
                    devHover = true;
                    break;
            }
        }
        if (data is not null && !DevBuild.IsPrivate(data))
        {
            throw new ArgumentException($"--data points into the folder the installed app uses: {data}");
        }
        Current = new DevHarness
        {
            Instance = instance,
            Paths = data is null ? null : new AppPaths(data),
            Theme = theme,
            Page = page,
            DetailsId = details,
            ReaderManga = readerManga,
            ReaderChapter = readerChapter,
            ReaderPage = readerPage,
            Mode = readerMode,
            Sheet = sheet,
            WindowWidth = width,
            WindowHeight = height,
            HubPort = hubPort,
            RenderOutput = render,
            RenderOnly = renderOnly,
            DevHover = devHover,
            BrushesOutput = brushesOutput,
            CycleThemeLater = cycleTheme,
            CycleThemeDelay = cycleDelay,
        };
    }

    public static AppPaths ResolvePaths() => Current?.Paths ?? AppPaths.Default;

    public static void ApplyThemeOverride()
    {
        if (Current?.Theme is { } theme)
        {
            Services.Settings.Theme = theme;
        }
    }

    public static async Task RunAsync()
    {
        if (Current is not { } harness)
        {
            return;
        }
        var window = App.MainWindow;
        if (harness.Page == "brushes")
        {
            window.AddRootPage("brushes", () => new Dev.BrushesProbePage(harness.BrushesOutput));
        }
        await window.NavigateRootAsync(harness.Page ?? AppHost.StartPage);
        if (Environment.GetEnvironmentVariable("TSUZUKI_PROBE") is { } probe)
        {
            foreach (var step in probe.Split(';', StringSplitOptions.RemoveEmptyEntries))
            {
                var probeParts = step.Split(':');
                if (probeParts.Length < 2)
                {
                    continue;
                }
                var delay = probeParts.Length >= 3 && int.TryParse(probeParts[2], out var parsedDelay) ? parsedDelay : 1500;
                await Task.Delay(delay);
                switch (probeParts[0])
                {
                    case "invokerow":
                        if (FindInvokableRow(window.Content, probeParts[1]) is { } button)
                        {
                            new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(button).Invoke();
                        }
                        else
                        {
                            Log.Error("probe", new InvalidOperationException($"row not found: {probeParts[1]}"));
                        }
                        break;
                    case "hero" when int.TryParse(probeParts[1], out var index):
                        if (NthHeroTile(window.Nav.Top, index) is { } probeTile)
                        {
                            Mark($"probe hero {probeTile.MangaId}");
                            await AppNav.OpenDetailsAsync(probeTile.MangaId, probeTile.Cover);
                            Mark("probe hero settled");
                        }
                        else
                        {
                            Log.Error("probe", new InvalidOperationException($"tile not found: {index}"));
                        }
                        break;
                    case "back":
                        Mark("probe back");
                        await window.GoBackAsync();
                        Mark("probe back settled");
                        break;
                }
            }
        }
        if (harness.Sheet == "pair")
        {
            await window.NavigateRootAsync("devices");
        }
        else if (harness.Sheet == "onboarding" && !window.SheetOpen)
        {
            Onboarding.Show();
        }
        else if (harness.Sheet == "languages")
        {
            _ = SourceLanguagesDialog.ShowAsync();
        }
        else if (harness.Sheet == "source" && Services.Engine?.Sources.All.OfType<Tsuzuki.Core.Extensions.JvmSource>().FirstOrDefault(s => s.Configurable) is { } configurable)
        {
            _ = SourceSettingsDialog.ShowAsync(configurable);
        }
        if (harness.DetailsId is { } details)
        {
            await AppNav.OpenDetailsAsync(details, null);
        }
        if (harness is { ReaderManga: { } manga, ReaderChapter: { } chapter })
        {
            if (harness.Mode is { } mode)
            {
                Services.Settings.ReaderMode = mode;
                Services.Settings.ReaderModeChosen = true;
            }
            await AppNav.OpenReaderAsync(manga, chapter, harness.ReaderPage, null);
        }
        if (harness.CycleThemeLater)
        {
            StartThemeCycle(window, harness.CycleThemeDelay);
        }
        if (harness.RenderOutput is { } output)
        {
            await Dev.RenderRun.RunAsync(window, output, harness.RenderOnly);
        }
    }

    public static void StartThemeCycle(MainWindow window, double delaySeconds)
    {
        themeTimer = window.DispatcherQueue.CreateTimer();
        themeTimer.Interval = TimeSpan.FromSeconds(delaySeconds);
        themeTimer.IsRepeating = false;
        themeTimer.Tick += (_, _) =>
        {
            Services.Settings.Theme = Services.Settings.Theme == ThemeChoice.Light ? ThemeChoice.Dark : ThemeChoice.Light;
            AppHost.ApplyTheme();
        };
        themeTimer.Start();
    }

    private static readonly System.Diagnostics.Stopwatch Clock = System.Diagnostics.Stopwatch.StartNew();
    private static long frames;
    private static bool counting;

    public static void Mark(string what)
    {
        if (Current is null || Environment.GetEnvironmentVariable("TSUZUKI_PROBE") is null)
        {
            return;
        }
        if (!counting)
        {
            counting = true;
            Microsoft.UI.Xaml.Media.CompositionTarget.Rendering += (_, _) => frames++;
        }
        try
        {
            File.AppendAllText(Path.Combine(ResolvePaths().Logs, "probe-marks.log"), $"{DateTime.Now:HH:mm:ss.fff} t={Clock.Elapsed.TotalMilliseconds:F1} frame={frames} {what}{Environment.NewLine}");
        }
        catch (IOException)
        {
        }
    }

    private sealed record HeroProbeTile(long MangaId, Microsoft.UI.Xaml.FrameworkElement Cover);

    private static HeroProbeTile? NthHeroTile(Microsoft.UI.Xaml.DependencyObject? root, int index)
    {
        var content = App.MainWindow.Content;
        var tiles = new List<(long Id, Microsoft.UI.Xaml.FrameworkElement Cover, double X, double Y)>();
        CollectHeroTiles(root, content, tiles);
        return tiles
            .Where(t => t.Y >= 0)
            .OrderBy(t => Math.Round(t.Y / 10))
            .ThenBy(t => t.X)
            .Select(t => new HeroProbeTile(t.Id, t.Cover))
            .ElementAtOrDefault(index);
    }

    private static void CollectHeroTiles(Microsoft.UI.Xaml.DependencyObject? root, Microsoft.UI.Xaml.UIElement content, List<(long, Microsoft.UI.Xaml.FrameworkElement, double, double)> into)
    {
        if (root is null)
        {
            return;
        }
        if (root is Controls.MangaTile { Data: { } data } tile)
        {
            var at = tile.TransformToVisual(content).TransformPoint(default);
            into.Add((data.MangaId, tile.CoverElement, at.X, at.Y));
            return;
        }
        if (root is Next.CoverTile { Data: { } coverData } cover)
        {
            var at = cover.TransformToVisual(content).TransformPoint(default);
            into.Add((coverData.MangaId, cover.CoverElement, at.X, at.Y));
            return;
        }
        var count = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            CollectHeroTiles(Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(root, i), content, into);
        }
    }

    private static Microsoft.UI.Xaml.Controls.Button? FindInvokableRow(Microsoft.UI.Xaml.DependencyObject? root, string nameText)
    {
        if (root is null)
        {
            return null;
        }
        if (root is Microsoft.UI.Xaml.Controls.Button { } button
            && Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(button)?.Contains(nameText) == true)
        {
            return button;
        }
        var count = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            if (FindInvokableRow(Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(root, i), nameText) is { } hit)
            {
                return hit;
            }
        }
        return null;
    }

    private static ReaderMode? ParseMode(string value) => value.ToLowerInvariant() switch
    {
        "single" => ReaderMode.Single,
        "double" => ReaderMode.Double,
        "strip" => ReaderMode.Webtoon,
        _ => null,
    };
}
