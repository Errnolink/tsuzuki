using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Pages;
using Tsuzuki.Core.Library;

namespace Tsuzuki.App.Next;

public sealed partial class HomePage : TzPage, ITzPage, ICoverHost
{
    private const int ShelfSize = 20;
    private const long MangaDexSource = 2499283573021220255;
    private static readonly TimeSpan PickUpAfter = TimeSpan.FromDays(14);

    private readonly StackPanel body;
    private readonly TextBlock greeting = ShellTheme.Text(string.Empty, "TzLargeTitle");
    private readonly HomeShelf continueShelf;
    private readonly HomeShelf newShelf;
    private readonly HomeShelf addedShelf;
    private readonly HomeShelf pickShelf;
    private readonly FrameworkElement empty;
    private readonly DispatcherQueueTimer reloadTimer;
    private bool shown;
    private bool dirty = true;
    private bool staleAfterReader;
    private bool entered;
    private int version;

    public HomePage()
    {
        AutomationProperties.SetName(this, "Home");
        greeting.Text = Greeting();
        AutomationProperties.SetHeadingLevel(greeting, AutomationHeadingLevel.Level1);
        continueShelf = new HomeShelf("Continue reading", "See all reading history", () => App.MainWindow.NavigateRootAsync("history"));
        newShelf = new HomeShelf("New chapters", "See all updates", () => App.MainWindow.NavigateRootAsync("updates"));
        addedShelf = new HomeShelf("Recently added", "See your whole library", () => App.MainWindow.NavigateRootAsync("library"));
        pickShelf = new HomeShelf("Pick up again", "See your whole library", () => App.MainWindow.NavigateRootAsync("library"));
        foreach (var shelf in (HomeShelf[])[continueShelf, newShelf, addedShelf, pickShelf])
        {
            shelf.Visibility = Visibility.Collapsed;
        }
        empty = BuildEmpty();
        empty.Visibility = Visibility.Collapsed;

        body = new StackPanel { Spacing = Tz.Space.Block };
        greeting.Margin = new Thickness(0, 0, 0, Tz.Space.Large - Tz.Space.Block);
        body.Children.Add(greeting);
        body.Children.Add(empty);
        body.Children.Add(continueShelf);
        body.Children.Add(newShelf);
        body.Children.Add(addedShelf);
        body.Children.Add(pickShelf);
        Content = new ScrollViewer
        {
            Content = body,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        };

        reloadTimer = DispatcherQueue.CreateTimer();
        reloadTimer.Interval = TimeSpan.FromMilliseconds(400);
        reloadTimer.IsRepeating = false;
        reloadTimer.Tick += (_, _) => _ = Log.Guard("home", ReloadAsync);

        if (Services.Engine is { } engine)
        {
            engine.Library.Changed += OnLibraryChanged;
        }
        AppHost.EngineReady += OnEngineReady;
        Ui.ReaderClosed += OnReaderClosed;
        App.MainWindow.Shell.ContentClassChanged += (_, _) => ApplyWidthClass();
        Loaded += (_, _) => ApplyWidthClass();
        ApplyWidthClass();
    }

    private void ApplyWidthClass()
    {
        var shell = App.MainWindow.Shell;
        var pad = Tz.Space.Page(shell.ContentClass);
        body.Padding = new Thickness(pad, Tz.Space.PageTop, pad, Tz.Space.ListEnd);
        foreach (var shelf in (HomeShelf[])[continueShelf, newShelf, addedShelf, pickShelf])
        {
            shelf.Bleed = pad;
        }
    }

    public void OnShown()
    {
        shown = true;
        greeting.Text = Greeting();
        if (dirty)
        {
            _ = Log.Guard("home", ReloadAsync);
        }
    }

    public void OnHidden() => shown = false;

    public IEnumerable<FrameworkElement> CoversOf(long mangaId)
    {
        foreach (var shelf in (HomeShelf[])[continueShelf, newShelf, addedShelf, pickShelf])
        {
            if (shelf.Visibility != Visibility.Visible)
            {
                continue;
            }
            foreach (var child in shelf.Row.Children)
            {
                var cover = child switch
                {
                    CoverTile { Data.MangaId: var id } tile when id == mangaId => tile.CoverElement,
                    HomeContinueCard { Entry.MangaId: var id } card when id == mangaId => card.CoverElement,
                    _ => null,
                };
                if (cover is not null)
                {
                    yield return cover;
                }
            }
        }
    }

    private void OnEngineReady(object? sender, EventArgs e) => Ui.Enqueue(DispatcherQueue, () =>
    {
        if (Services.Engine is { } engine)
        {
            engine.Library.Changed -= OnLibraryChanged;
            engine.Library.Changed += OnLibraryChanged;
        }
        dirty = true;
        if (shown)
        {
            _ = Log.Guard("home", ReloadAsync);
        }
    }, "home-engine");

    private void OnLibraryChanged(object? sender, LibraryChangedEventArgs e) => Ui.Enqueue(DispatcherQueue, () =>
    {
        if (e.IsProgressOnly && Ui.ReaderOpen)
        {
            staleAfterReader = true;
            return;
        }
        QueueReload();
    }, "home-changed");

    private void OnReaderClosed(object? sender, EventArgs e)
    {
        if (!staleAfterReader)
        {
            return;
        }
        staleAfterReader = false;
        QueueReload();
    }

    private void QueueReload()
    {
        dirty = true;
        if (!shown)
        {
            return;
        }
        reloadTimer.Stop();
        reloadTimer.Start();
    }

    private async Task ReloadAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var my = ++version;
        dirty = false;
        var library = engine.Library;
        var continueTask = library.GetContinueReadingAsync(ShelfSize);
        var updatesTask = library.GetUpdatesAsync(Tsuzuki.Presentation.ShellViewModel.UpdatesShown);
        var entriesTask = library.GetLibraryAsync();
        await Task.WhenAll(continueTask, updatesTask, entriesTask);
        if (my != version)
        {
            return;
        }
        var continuing = continueTask.Result;
        var updates = updatesTask.Result;
        var entries = entriesTask.Result;
        var byId = entries.DistinctBy(e => e.MangaId).ToDictionary(e => e.MangaId);

        var continuingIds = continuing.Select(c => c.MangaId).ToHashSet();
        var fresh = updates
            .Where(u => !u.Read && !continuingIds.Contains(u.MangaId))
            .GroupBy(u => u.MangaId)
            .Select(g => (Latest: g.MaxBy(u => u.DateFetch)!, Count: g.Count()))
            .OrderByDescending(g => g.Latest.DateFetch)
            .ToList();
        var cutoff = DateTimeOffset.Now.Add(-PickUpAfter).ToUnixTimeMilliseconds();
        var added = entries.Where(e => e.DateAdded > 0).OrderByDescending(e => e.DateAdded).Take(ShelfSize).ToList();
        var pick = entries
            .Where(e => e.UnreadCount > 0 && e.LastReadAt > 0 && e.LastReadAt < cutoff)
            .OrderByDescending(e => e.LastReadAt)
            .Take(ShelfSize)
            .ToList();

        var isEmpty = entries.Count == 0 && continuing.Count == 0;
        empty.Visibility = isEmpty ? Visibility.Visible : Visibility.Collapsed;

        SyncCards(continueShelf, continuing);
        SyncTiles(newShelf, [.. fresh.Take(ShelfSize).Select(f => NewTile(f.Latest, f.Count, byId.GetValueOrDefault(f.Latest.MangaId)))]);
        SyncTiles(addedShelf, [.. added.Select(e => Tile(e, "Added " + Format.Relative(e.DateAdded)))]);
        SyncTiles(pickShelf, [.. pick.Select(e => Tile(e, $"{e.UnreadCount:N0} unread"))]);

        if (!entered)
        {
            entered = true;
            var i = 0;
            foreach (UIElement section in body.Children)
            {
                if (section.Visibility == Visibility.Visible)
                {
                    _ = Motion.FadeIn(section, Motion.Medium1, rise: 12, delay: TimeSpan.FromMilliseconds(40 * i++));
                }
            }
        }
    }

    private static TileData Tile(LibraryEntry e, string caption) =>
        new(e.MangaId, e.Title, e.ThumbnailUrl, caption, e.UnreadCount, !e.Readable, e.IsMerged, e, InLibrary: true, Source: e.Source) { CoverSource = e.CoverSource };

    private static TileData NewTile(UpdateEntry latest, int count, LibraryEntry? entry)
    {
        var caption = Format.Relative(latest.DateFetch);
        return entry is null
            ? new(latest.MangaId, latest.Title, latest.ThumbnailUrl, caption, count, false, false, latest, InLibrary: true, Source: latest.Source) { CoverSource = latest.CoverSource }
            : new(entry.MangaId, entry.Title, entry.ThumbnailUrl, caption, count, !entry.Readable, entry.IsMerged, entry, InLibrary: true, Source: entry.Source) { CoverSource = entry.CoverSource };
    }

    private static void SyncTiles(HomeShelf shelf, IReadOnlyList<TileData> items)
    {
        var row = shelf.Row.Children;
        while (row.Count > items.Count)
        {
            row.RemoveAt(row.Count - 1);
        }
        for (var i = 0; i < items.Count; i++)
        {
            if (i >= row.Count)
            {
                var tile = new CoverTile { Width = Tz.Layout.ShelfCover };
                tile.Clicked += (_, clicked) => _ = Log.Guard("home-tile", () => clicked.Data is { } data ? AppNav.OpenDetailsAsync(data.MangaId, (FrameworkElement?)clicked.CoverElement) : Task.CompletedTask);
                row.Add(tile);
            }
            ((CoverTile)row[i]).Data = items[i];
        }
        shelf.Visibility = items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private static void SyncCards(HomeShelf shelf, IReadOnlyList<ContinueEntry> items)
    {
        var row = shelf.Row.Children;
        while (row.Count > items.Count)
        {
            row.RemoveAt(row.Count - 1);
        }
        for (var i = 0; i < items.Count; i++)
        {
            if (i >= row.Count)
            {
                row.Add(new HomeContinueCard());
            }
            ((HomeContinueCard)row[i]).Bind(items[i]);
        }
        shelf.Visibility = items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private static string Greeting() => DateTime.Now.Hour switch
    {
        >= 5 and < 12 => "Good morning",
        >= 12 and < 18 => "Good afternoon",
        _ => "Good evening",
    };

    private static FrameworkElement BuildEmpty()
    {
        var art = ShellTheme.Glyph(Icons.Library, Tz.Icon.Empty);
        art.HorizontalAlignment = HorizontalAlignment.Center;
        art.Foreground = ShellTheme.Brush("TextFillColorTertiaryBrush");
        AutomationProperties.SetAccessibilityView(art, AccessibilityView.Raw);

        var title = ShellTheme.Text("Your shelves are empty", "TzSubtitle");
        title.HorizontalAlignment = HorizontalAlignment.Center;
        title.Margin = new Thickness(0, Tz.Space.Large, 0, 0);
        var text = new TextBlock
        {
            Text = "Find something to read, or bring your library in from a backup.",
            Style = ShellTheme.Style("TzBody"),
            Foreground = ShellTheme.Brush("TextFillColorSecondaryBrush"),
            TextWrapping = TextWrapping.Wrap,
            TextAlignment = TextAlignment.Center,
            MaxWidth = Tz.Measure.Message,
            Margin = new Thickness(0, Tz.Space.Compact, 0, Tz.Space.Large),
        };

        var import = Action(Icons.FolderInput, "Import backup", accent: false, SettingsPage.RestoreAsync);
        var explore = Action(Icons.Globe, "Browse", accent: true, () => AppNav.OpenBrowseAsync(MangaDexSource));
        var actions = new ButtonRow(explore, import) { HorizontalAlignment = HorizontalAlignment.Center };

        var panel = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, Padding = new Thickness(Tz.Space.Block, Tz.Space.ListEnd, Tz.Space.Block, Tz.Space.ListEnd) };
        panel.Children.Add(art);
        panel.Children.Add(title);
        panel.Children.Add(text);
        panel.Children.Add(actions);
        return new Border
        {
            CornerRadius = Design.Tz.Radius("TzCardRadius"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Background = ShellTheme.Brush("TzCardBackground"),
            BorderBrush = ShellTheme.Brush("CardStrokeColorDefaultBrush"),
            Child = panel,
        };
    }

    private static Button Action(string glyph, string label, bool accent, Func<Task> run)
    {
        var content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small };
        content.Children.Add(ShellTheme.Glyph(glyph, Tz.Icon.Medium));
        content.Children.Add(new TextBlock { Text = label });
        var button = new Button { Content = content, Padding = new Thickness(Tz.Space.Medium, Tz.Space.Compact, Tz.Space.Medium, Tz.Space.Compact) };
        button.Style = ShellTheme.Style(accent ? "TzAccentButton" : "TzTonalButton");
        AutomationProperties.SetName(button, label);
        button.Click += (_, _) => _ = Log.Guard("home-empty", async () =>
        {
            if (!Services.Settings.OnboardingDone)
            {
                Services.Settings.OnboardingDone = true;
                Services.Settings.Save();
            }
            await run();
        });
        return button;
    }
}
