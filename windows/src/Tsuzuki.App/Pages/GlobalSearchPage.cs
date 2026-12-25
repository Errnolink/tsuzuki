using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Next;
using Tsuzuki.Core.Sources;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Pages;

public sealed partial class GlobalSearchPage : TzPage, ITzPage
{
    private readonly string text;
    private readonly IReadOnlyList<ISource> sources;
    private readonly GlobalSearch search = new();
    private readonly StackPanel body = new() { Spacing = Tz.Space.Large };
    private readonly StackPanel shelves = new() { Spacing = Tz.Space.Large };
    private readonly TextBlock summary = ShellTheme.Text(string.Empty, "TzCaption");
    private readonly ProgressRing ring = new() { Width = Tz.Size.Badge, Height = Tz.Size.Badge, VerticalAlignment = VerticalAlignment.Center };
    private readonly List<(int Order, HomeShelf Shelf)> shown = [];
    private bool started;

    public GlobalSearchPage(string text, IReadOnlyList<ISource> sources)
    {
        this.text = text;
        this.sources = sources;
        var name = $"\u201c{text}\u201d";
        AutomationProperties.SetName(this, name);
        var heading = ShellTheme.Text(name, "TzLargeTitle");
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level1);
        summary.VerticalAlignment = VerticalAlignment.Center;
        AutomationProperties.SetLiveSetting(summary, AutomationLiveSetting.Polite);
        body.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Medium, Children = { heading, summary, ring } });
        body.Children.Add(shelves);
        Content = new ScrollViewer { Content = body, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        SizeChanged += (_, _) => ApplyPadding();
        Unloaded += (_, _) => search.Dispose();
        ApplyPadding();
    }

    public void OnShown()
    {
        if (!started)
        {
            started = true;
            _ = Log.Guard("global-search", RunAsync);
        }
    }

    private void ApplyPadding()
    {
        var pad = Tz.Space.Page(App.MainWindow.Shell.ContentClass);
        body.Padding = new Thickness(pad, Tz.Space.PageTop, pad, Tz.Space.ListEnd);
    }

    private async Task RunAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var owned = await engine.Library.GetFavouriteKeysAsync();
        int asked = 0, titles = 0;
        List<string> failed = [];
        ring.IsActive = true;
        summary.Text = $"Asking {sources.Count} sources\u2026";
        var finished = await search.RunAsync(text, sources, answer =>
        {
            asked++;
            if (answer.State == SourceAnswerState.Failed)
            {
                failed.Add(BrowsePage.SourceLabel(answer.Source, sources));
            }
            else if (answer.State == SourceAnswerState.Found)
            {
                titles += answer.Mangas.Count;
                Add(answer, owned);
            }
            summary.Text = $"{titles} titles, {asked} of {sources.Count} sources";
        });
        if (!finished)
        {
            return;
        }
        ring.IsActive = false;
        summary.Text = (titles == 0 ? "Nothing found" : titles == 1 ? "1 title" : $"{titles} titles")
            + (failed.Count == 0 ? string.Empty : $". No answer from {string.Join(", ", failed)}");
    }

    private void Add(SourceAnswer answer, IReadOnlySet<string> owned)
    {
        var order = sources.ToList().IndexOf(answer.Source);
        var label = BrowsePage.SourceLabel(answer.Source, sources);
        var shelf = new HomeShelf(label, $"See all results from {label}", () => AppNav.OpenBrowseAsync(answer.Source.Id, text));
        foreach (var manga in answer.Mangas)
        {
            var kept = owned.Contains($"{answer.Source.Id}|{manga.Url}");
            var tile = new MangaTile
            {
                Width = Tz.Layout.ShelfCover,
                Data = new TileData(0, manga.Title, manga.ThumbnailUrl, string.Empty, 0, false, false, manga, kept, null, answer.Source.Id),
            };
            tile.Click += (_, _) => _ = Log.Guard("global-search-open", () => OpenAsync(answer.Source.Id, manga, tile));
            shelf.Row.Children.Add(tile);
        }
        var at = shown.Count(s => s.Order < order);
        shown.Insert(at, (order, shelf));
        shelves.Children.Insert(at, shelf);
    }

    private static async Task OpenAsync(long source, SManga manga, MangaTile tile)
    {
        if (Services.Engine is { } engine)
        {
            await AppNav.OpenDetailsAsync(await engine.Library.UpsertFromSourceAsync(source, manga), tile.CoverElement);
        }
    }
}
