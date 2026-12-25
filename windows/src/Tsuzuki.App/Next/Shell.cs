using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Pages;
using Tsuzuki.Core.Library;
using VirtualKey = Windows.System.VirtualKey;

namespace Tsuzuki.App.Next;

public sealed record SearchScope(string Label, long SourceId);

public sealed record SearchRequest(string Text, SearchScope? Scope)
{
    public override string ToString() => Scope is null ? $"Show “{Text}” in your library" : $"Search {Scope.Label} for “{Text}”";
}

public sealed class Shell
{
    private const double CompactBelow = 1008;

    private readonly MainWindow window;
    private readonly AutoSuggestBox search;
    private readonly Flyout searchFlyout = new();
    private bool narrow;
    private bool narrowExpanded;
    private Tsuzuki.Presentation.WidthClass contentClass = Tsuzuki.Presentation.WidthClass.Regular;
    private Tsuzuki.Presentation.ShellViewModel? model;

    public Shell(MainWindow window)
    {
        this.window = window;

        search = new AutoSuggestBox
        {
            PlaceholderText = "Search",
            QueryIcon = ShellTheme.Glyph(Icons.Search),
            VerticalAlignment = VerticalAlignment.Center,
        };
        AutomationProperties.SetName(search, "Search library, titles, commands");
        AutomationProperties.SetHelpText(search, "Type to filter your library. Press Enter to open the command palette.");
        AutomationProperties.SetAcceleratorKey(search, "Control+K");
        search.TextChanged += (box, args) =>
        {
            if (args.Reason == AutoSuggestionBoxTextChangeReason.UserInput)
            {
                window.RaiseSearchChanged(search.Text);
                if (search.Text.Trim().Length > 0 && (window.Nav.CurrentRoot != "library" || window.Nav.CanGoBack))
                {
                    _ = Log.Guard("next-search", () => window.NavigateRootAsync("library"));
                }
            }
        };
        search.QuerySubmitted += (_, args) => window.OpenPalette(args.QueryText.Trim());
        search.KeyDown += (_, e) =>
        {
            if (e.Key != VirtualKey.Escape)
            {
                return;
            }
            e.Handled = true;
            if (search.Text.Length > 0)
            {
                search.Text = string.Empty;
                window.RaiseSearchChanged(string.Empty);
            }
            window.Nav.Host.Focus(FocusState.Programmatic);
        };
        searchFlyout.Opened += (_, _) => search.Focus(FocusState.Keyboard);

        WirePane();
        ApplyPane();

        AppHost.EngineReady += (_, _) => Ui.Enqueue(window.DispatcherQueue, OnEngineReady, "next-shell");
        Ui.ReaderClosed += (_, _) => model?.ReaderClosed();
    }

    public NavPane Pane { get; private set; } = new();

    private void WirePane()
    {
        Pane.Back.Click += (_, _) => window.StepBack();
        Pane.SearchButton.Click += (_, _) => FocusSearch();
        Pane.ToggleRequested += (_, _) => TogglePane();
        Pane.CommandsRequested += (_, _) => window.OpenPalette(search.Text.Trim());
        Pane.CategoryRequested += (_, uid) => _ = Log.Guard("category", async () =>
        {
            Services.Settings.LibraryCategory = uid;
            Services.Settings.Save();
            await window.NavigateRootAsync("library");
            if (window.Nav.Root("library") is LibraryPage library) await library.SelectCategoryAsync();
        });
        Pane.Navigate += (_, key) => _ = Log.Guard("next-nav", () => window.NavigateRootAsync(key));
        Pane.SourceInvoked += (_, id) => _ = Log.Guard("next-source", () => AppNav.OpenBrowseAsync(id));
    }

    public Tsuzuki.Presentation.WidthClass ContentClass => contentClass;

    /// <summary>No room for every column or for tools beside a heading.</summary>
    public bool Tight { get; private set; }

    public event EventHandler? ContentClassChanged;

    public void ContentWidthChanged(double width)
    {
        var next = Tsuzuki.Presentation.WindowClass.Classify(width);
        var tight = width < Tsuzuki.Presentation.WindowClass.TightBelow;
        if (next == contentClass && tight == Tight)
        {
            return;
        }
        contentClass = next;
        Tight = tight;
        ApplyChrome();
        ContentClassChanged?.Invoke(this, EventArgs.Empty);
    }

    private void ApplyChrome()
    {
        if (Pane.Compact)
        {
            Pane.SearchHost.Child = null;
            search.Width = Tz.Measure.Panel;
            searchFlyout.Content = search;
        }
        else
        {
            searchFlyout.Hide();
            searchFlyout.Content = null;
            search.Width = double.NaN;
            Pane.SearchHost.Child = search;
        }
    }

    public string SearchText => search.Text;

    public IReadOnlyList<SearchScope> SearchScopes => AppHost.ListedSources() is { Count: > 0 } all
        ? [.. all.Select(s => new SearchScope(BrowsePage.SourceLabel(s, all), s.Id))]
        : [];

    public void SubmitSearch(SearchRequest request)
    {
        if (request.Text.Length == 0)
        {
            return;
        }
        if (request.Scope is not { } scope)
        {
            search.Text = request.Text;
            window.RaiseSearchChanged(request.Text);
            _ = Log.Guard("search", () => window.NavigateRootAsync("library"));
            return;
        }
        _ = Log.Guard("search", async () =>
        {
            await window.NavigateRootAsync("browse");
            if (window.Nav.Root("browse") is BrowsePage browse)
            {
                browse.Search(request.Text, scope.SourceId);
            }
        });
    }

    public void ClearSearch() => search.Text = string.Empty;

    public void FocusSearch()
    {
        if (Pane.Compact) searchFlyout.ShowAt(Pane.SearchButton);
        else search.Focus(FocusState.Keyboard);
    }

    public void Select(string key) => Pane.Select(key);

    public void WindowWidthChanged(double width)
    {
        var next = width < CompactBelow;
        if (next == narrow)
        {
            return;
        }
        narrow = next;
        narrowExpanded = false;
        ApplyPane();
    }


    private void TogglePane()
    {
        if (Ui.ReaderOpen)
        {
            _ = Reader.ReaderPage.CloseCurrentAsync();
            return;
        }
        if (narrow)
        {
            narrowExpanded = !narrowExpanded;
        }
        else
        {
            Services.Settings.NextPaneCompact = !Services.Settings.NextPaneCompact;
            Services.Settings.Save();
        }
        ApplyPane();
    }

    private void ApplyPane()
    {
        var compact = narrow ? !narrowExpanded : Services.Settings.NextPaneCompact;
        Pane.Compact = compact;
        Pane.Width = compact ? Tz.Size.NavCompact : Tz.Size.NavOpen + Tz.Size.NavIcon * (Tz.TextScale - 1);
        ApplyChrome();
    }

    private void OnEngineReady()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        ShowSources(engine);
        engine.Extensions.Changed += (_, _) => Ui.Enqueue(window.DispatcherQueue, () => ShowSources(engine), "next-sources");
        AppHost.ListedSourcesChanged += (_, _) => ShowSources(engine);
        engine.Downloads.Changed += (_, _) => Ui.Enqueue(window.DispatcherQueue, Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () => Pane.SetDownloads(engine.Downloads.Count), "next-downloads");
        Pane.SetDownloads(engine.Downloads.Count);
        model = new Tsuzuki.Presentation.ShellViewModel(engine.Library, new DispatcherUi(window.DispatcherQueue), () => Ui.ReaderOpen);
        model.Changed += (_, _) => Pane.SetUpdates(model.UnreadUpdates);
        engine.Library.Changed += (_, change) =>
        {
            if (!change.IsProgressOnly) Ui.Enqueue(window.DispatcherQueue, LoadCategories, "sidebar categories");
        };
        LoadCategories();
    }

    private int categoryVersion;
    private void LoadCategories() => _ = Log.Guard("sidebar categories", async () =>
    {
        if (Services.Engine is not { } engine) return;
        var version = ++categoryVersion;
        var categories = await engine.Library.GetCategoriesAsync();
        var uncategorized = categories.Count > 0 && await engine.Library.HasUncategorisedAsync();
        if (version == categoryVersion) Pane.SetCategories(categories, uncategorized);
    });

    private void ShowSources(Tsuzuki.Core.Engine engine)
    {
        var all = AppHost.ListedSources();
        var icons = engine.Extensions.Installed.SelectMany(e => e.Sources.Select(s => (s.Id, e.IconUrl))).DistinctBy(s => s.Id).ToDictionary(s => s.Id, s => s.IconUrl);
        Pane.SetSources([.. all.Select(s => (s.Id, BrowsePage.SourceLabel(s, all), icons.GetValueOrDefault(s.Id)))]);
    }
}
