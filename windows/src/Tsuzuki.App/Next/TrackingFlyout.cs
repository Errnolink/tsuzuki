using Microsoft.UI.Input;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Tracking;
using Tsuzuki.Presentation;
using Windows.System;
using Windows.UI.Core;

namespace Tsuzuki.App.Next;

internal sealed class CoreTrackService(Tsuzuki.Core.Tracking.TrackService service) : ITrackService, ITrackerLinkSource
{
    public IReadOnlyList<ITracker> Trackers => service.Trackers;

    public ITracker? Tracker(int syncId) => service.Tracker(syncId);

    public Task<IReadOnlyList<BackupTracking>> GetAsync(long mangaId, CancellationToken ct = default) => service.GetAsync(mangaId, ct);

    public Task<BackupTracking> BindAsync(long mangaId, ITracker tracker, TrackSearchResult result, double highestRead, CancellationToken ct = default) =>
        service.BindAsync(mangaId, tracker, result, highestRead, ct);

    public Task UnbindAsync(long mangaId, int syncId, CancellationToken ct = default) => service.UnbindAsync(mangaId, syncId, ct);

    public Task SaveAsync(long mangaId, BackupTracking before, BackupTracking edited, CancellationToken ct = default) => service.SaveAsync(mangaId, before, edited, ct);

    public Task RefreshAsync(long mangaId, CancellationToken ct = default) => service.RefreshAsync(mangaId, ct);

    public async Task<IReadOnlyList<TrackerWebLink>> GetLinksAsync(long mangaId, CancellationToken ct = default) =>
        Services.AutoTrack is { } linker ? await linker.OpenLinksAsync(mangaId, ct) : [];
}

public sealed class TrackingFlyout
{
    public static Flyout Create(long mangaId, Func<string> title, Func<double> highestRead, Action<int>? tracksChanged)
    {
        var session = new Session(mangaId, title, highestRead, tracksChanged);
        var style = new Style(typeof(FlyoutPresenter)) { BasedOn = (Style)Application.Current.Resources["DefaultFlyoutPresenterStyle"] };
        style.Setters.Add(new Setter(FrameworkElement.MaxWidthProperty, Tz.Measure.Message + (2 * Tz.Space.Hairline)));
        style.Setters.Add(new Setter(ScrollViewer.HorizontalScrollModeProperty, ScrollMode.Disabled));
        style.Setters.Add(new Setter(ScrollViewer.HorizontalScrollBarVisibilityProperty, ScrollBarVisibility.Disabled));
        style.Setters.Add(new Setter(Control.PaddingProperty, new Thickness(0)));
        var flyout = new Flyout { Placement = FlyoutPlacementMode.Bottom, FlyoutPresenterStyle = style, Content = session.BuildShell() };
        flyout.Opened += (_, _) => _ = session.OpenAsync(flyout);
        flyout.Closed += (_, _) => session.ReturnFocus();
        return flyout;
    }

    private sealed class Session(long mangaId, Func<string> title, Func<double> highestRead, Action<int>? tracksChanged)
    {
        private readonly Fade fade = new();
        private TrackingViewModel? vm;
        private string? shown;
        private Grid? body;
        private Grid viewCards = null!;
        private Grid viewSearch = null!;
        private StackPanel cardsHost = null!;
        private ScrollViewer cardsScroll = null!;
        private TextBlock headerText = null!;
        private Button searchBack = null!;
        private TextBlock searchText = null!;
        private TextBox searchBox = null!;
        private StackPanel resultsHost = null!;
        private TextBlock searchError = null!;
        private int searchTrackerId;
        private string searchTrackerName = string.Empty;
        private readonly Dictionary<int, CardControls> controls = [];

        public FrameworkElement BuildShell()
        {
            headerText = new TextBlock { Text = "Tracking", Style = (Style)Application.Current.Resources["TzSubtitle"] };
            cardsHost = new StackPanel { Spacing = Tz.Space.Small };
            cardsScroll = new ScrollViewer
            {
                Content = cardsHost,
                Padding = new Thickness(Tz.Space.Large, 0, Tz.Space.Large, Tz.Space.Medium),
                HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                HorizontalScrollMode = ScrollMode.Disabled,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            };
            var cardsRegion = new Grid();
            cardsRegion.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            cardsRegion.RowDefinitions.Add(new RowDefinition());
            cardsRegion.Children.Add(Head("Tracking"));
            Grid.SetRow(cardsScroll, 1);
            cardsRegion.Children.Add(cardsScroll);
            viewCards = new Grid
            {
                OpacityTransition = new ScalarTransition { Duration = TimeSpan.FromMilliseconds(160) },
                Children = { cardsRegion },
            };

            searchBox = new TextBox { PlaceholderText = "Search", Margin = new Thickness(Tz.Space.Large, 0, Tz.Space.Large, Tz.Space.Small) };
            AutomationProperties.SetName(searchBox, "Search query");
            searchBox.KeyDown += (_, e) =>
            {
                if (e.Key == VirtualKey.Enter)
                {
                    e.Handled = true;
                    _ = Log.Guard("tracking-search", SubmitAsync);
                }
            };
            resultsHost = new StackPanel { Spacing = Tz.Space.XSmall };
            searchError = new TextBlock { Style = (Style)Application.Current.Resources["TzCaption"], Foreground = Theme.Brush("TzDanger"), TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
            var resultsScroll = new ScrollViewer
            {
                Content = new StackPanel { Children = { searchError, resultsHost } },
                Padding = new Thickness(Tz.Space.Large, 0, Tz.Space.Large, Tz.Space.Medium),
                HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                HorizontalScrollMode = ScrollMode.Disabled,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            };
            var searchRegion = new Grid();
            searchRegion.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            searchRegion.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            searchRegion.RowDefinitions.Add(new RowDefinition());
            searchRegion.Children.Add(Head(null));
            Grid.SetRow(searchBox, 1);
            searchRegion.Children.Add(searchBox);
            Grid.SetRow(resultsScroll, 2);
            searchRegion.Children.Add(resultsScroll);
            viewSearch = new Grid
            {
                Visibility = Visibility.Collapsed,
                OpacityTransition = new ScalarTransition { Duration = TimeSpan.FromMilliseconds(160) },
                Children = { searchRegion },
            };

            body = new Grid
            {
                Width = Tz.Measure.Message,
                MaxHeight = Tz.Measure.Sheet,
                Children = { viewCards, viewSearch },
            };
            AutomationProperties.SetName(body, "Tracking");
            body.KeyDown += OnKeyDown;
            return body;
        }

        private Grid Head(string? text)
        {
            var head = new Grid { Padding = new Thickness(Tz.Space.Large, Tz.Space.Medium, Tz.Space.Large, Tz.Space.Small) };
            if (text is null)
            {
                var headRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small };
                try
                {
                    searchBack = ToolButton.Create(Icons.ArrowLeft, "Back to tracking");
                    searchBack.Click += (_, _) => _ = Log.Guard("tracking-back", ShowCardsAsync);
                    searchText = new TextBlock { Style = (Style)Application.Current.Resources["TzSubtitle"], VerticalAlignment = VerticalAlignment.Center };
                    headRow.Children.Add(searchBack);
                    headRow.Children.Add(searchText);
                }
                catch (Exception failure)
                {
                    try
                    {
                        searchBack = new Button { Content = "Back" };
                        searchBack.Click += (_, _) => _ = Log.Guard("tracking-back", ShowCardsAsync);
                        headRow.Children.Add(searchBack);
                        searchText = new TextBlock { Text = "Search" };
                        headRow.Children.Add(searchText);
                    }
                    catch (Exception nested)
                    {
                        Log.Error("tracking-head-fallback", nested);
                    }
                    Log.Error("tracking-head", failure);
                }
                head.Children.Add(headRow);
                return head;
            }
            headerText.Text = text;
            head.Children.Add(headerText);
            return head;
        }

        public async Task OpenAsync(Flyout flyout)
        {
            if (Services.Engine is not { } engine)
            {
                flyout.Hide();
                return;
            }
            body!.Tag = flyout;
            var links = new CoreTrackService(engine.Tracking);
            vm = new TrackingViewModel(mangaId, links, links, new DispatcherUi(Microsoft.UI.Dispatching.DispatcherQueue.GetForCurrentThread()))
            {
                HighestRead = highestRead(),
            };
            vm.Failed += (_, name) => Toasts.Show("Couldn't update " + name, null, Icons.Alert);
            vm.Changed += (_, _) =>
            {
                tracksChanged?.Invoke(vm.Rows.Count);
                ShowChanges();
            };
            if (Services.AutoTrack is { } linker)
            {
                linker.Bound += OnAutoBound;
            }
            flyout.Closed += OnFlyoutClosed;
            shown = null;
            await vm.LoadAsync(title());
        }

        private void OnFlyoutClosed(object sender, object args)
        {
            if (sender is Flyout flyout)
            {
                flyout.Closed -= OnFlyoutClosed;
            }
            if (Services.AutoTrack is { } linker)
            {
                linker.Bound -= OnAutoBound;
            }
        }

        private void OnAutoBound(object? sender, (long MangaId, ITracker Tracker) bound)
        {
            if (bound.MangaId != mangaId || vm is null)
            {
                return;
            }
            var trackerId = bound.Tracker.Id;
            Toasts.Show(
                "Linked to " + bound.Tracker.Name,
                title(),
                Icons.Check,
                actionLabel: "Undo",
                action: lead => _ = Log.Guard("autotrack-undo", async () =>
                {
                    await Services.AutoTrack!.UndoAsync(mangaId, trackerId);
                    if (vm is not null)
                    {
                        await vm.LoadAsync(title());
                    }
                }),
                seconds: 6);
            _ = Log.Guard("autotrack-refresh", async () =>
            {
                if (vm is not null)
                {
                    await vm.LoadAsync(title());
                }
            });
        }

        // A press shows at once: the rows hold the new value long before the site has answered.
        private void ShowChanges()
        {
            if (Layout() == shown)
            {
                foreach (var row in vm!.Rows)
                {
                    RefreshRow(row.SyncId);
                }
                return;
            }
            var focused = Focused();
            var name = focused is not null && Focusables(cardsHost).Contains(focused) ? AutomationProperties.GetName(focused) : null;
            RebuildCards();
            if (viewSearch.Visibility != Visibility.Visible)
            {
                Microsoft.UI.Dispatching.DispatcherQueue.GetForCurrentThread().TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () => FocusCard(name));
            }
        }

        // Everything a card is built from. The values a card can change by itself are left out.
        private string Layout() => string.Join('\n',
            vm!.Rows.Select(r => string.Join('|', r.SyncId, r.TrackTitle, r.TrackerName, r.Subtitle, r.Url, r.StatusOptions.Count, string.Join(',', r.ScoreOptions.Select(o => o.Label))))
                .Concat(vm.Links.Select(l => l.ToString()))
                .Concat(vm.OpenLinks.Select(l => l.ToString())));

        private void RebuildCards()
        {
            if (vm is null)
            {
                return;
            }
            shown = Layout();
            cardsHost.Children.Clear();
            controls.Clear();
            foreach (var row in vm.Rows)
            {
                cardsHost.Children.Add(Card(row));
            }
            foreach (var link in vm.Links)
            {
                var tracker = Services.Engine?.Tracking.Tracker(link.TrackerId);
                if (tracker is null)
                {
                    continue;
                }
                cardsHost.Children.Add(link.SignedIn ? LinkCard(link) : SignInRow(link, tracker));
            }
            foreach (var open in vm.OpenLinks)
            {
                cardsHost.Children.Add(OpenRow(open));
            }
        }

        private Grid Card(TrackRow row)
        {
            var root = CardShell();
            var confirmed = new StackPanel { Spacing = Tz.Space.Small };
            var removal = BuildRemoval(row, root, confirmed);
            removal.Visibility = Visibility.Collapsed;
            root.Children.Add(confirmed);
            root.Children.Add(removal);
            confirmed.Children.Add(HeaderRow(row, removal, confirmed));
            confirmed.Children.Add(FieldsRow(row));
            return root;
        }

        private Grid BuildRemoval(TrackRow row, Grid root, UIElement confirmed)
        {
            var panel = new StackPanel { Spacing = Tz.Space.Small };
            panel.Children.Add(new TextBlock { Text = "Remove this title from " + row.TrackerName + "?", TextWrapping = TextWrapping.Wrap, Style = (Style)Application.Current.Resources["TzBody"] });
            var cancel = new Button { Content = "Cancel", Style = (Style)Application.Current.Resources["TzGhostButton"] };
            cancel.Click += (_, _) =>
            {
                root.Children[1].Visibility = Visibility.Collapsed;
                root.Children[0].Visibility = Visibility.Visible;
            };
            var remove = new Button { Content = "Remove", Style = (Style)Application.Current.Resources["TzTonalButton"], Foreground = Theme.Brush("TzDanger") };
            AutomationProperties.SetName(remove, "Remove tracking");
            remove.Click += (_, _) => _ = Log.Guard("tracking-remove", async () =>
            {
                await vm!.RemoveAsync(row.SyncId);
            });
            panel.Children.Add(new ButtonRow(ControlSize.List(cancel), ControlSize.List(remove)) { HorizontalAlignment = HorizontalAlignment.Left });
            return new Grid { Visibility = Visibility.Collapsed, Children = { panel } };
        }

        private Grid HeaderRow(TrackRow row, UIElement removal, UIElement confirmed)
        {
            var head = Head3();
            head.Children.Add(TrackerLogo.Tile(row.Service, row.TrackerName));
            var names = new StackPanel { Margin = new Thickness(Tz.Space.Small, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
            AddNames(names, row.TrackerName, row.Native && !row.SignedIn ? row.Subtitle : string.Empty);
            ToolTipService.SetToolTip(names, row.TrackTitle);
            Grid.SetColumn(names, 1);
            head.Children.Add(names);
            var more = new Button { Style = (Style)Application.Current.Resources["TzIconButton"], Content = new FontIcon { Glyph = Icons.More, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Medium } };
            AutomationProperties.SetName(more, "More actions for " + row.TrackerName);
            ToolTipService.SetToolTip(more, "More actions");
            more.Flyout = CardMenu(row, removal, confirmed);
            Grid.SetColumn(more, 2);
            head.Children.Add(more);
            return head;
        }

        private MenuFlyout CardMenu(TrackRow row, UIElement removal, UIElement confirmed)
        {
            var menu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
            if (row.Native && row.SignedIn)
            {
                var again = new MenuFlyoutItem { Text = "Search again", Icon = DetailsTheme.Icon(Icons.Search) };
                again.Click += (_, _) => _ = Log.Guard("tracking-search-again", () => ShowSearchAsync(row.SyncId, row.TrackerName));
                menu.Items.Add(again);
            }
            if (!row.SignedIn && Services.Engine?.Tracking.Tracker(row.SyncId) is IBrowserTracker { Unavailable: null } tracker)
            {
                var signIn = new MenuFlyoutItem { Text = "Sign in", Icon = DetailsTheme.Icon(Icons.Account) };
                signIn.Click += (_, _) => _ = Log.Guard("tracking-sign-in", () => SignInAsync(tracker));
                menu.Items.Add(signIn);
            }
            if (row.Url is { } url)
            {
                var open = new MenuFlyoutItem { Text = "Open in browser", Icon = DetailsTheme.Icon(Icons.ExternalLink) };
                open.Click += (_, _) => _ = Log.Guard("tracking-open", async () => await Launcher.LaunchUriAsync(new Uri(url)));
                menu.Items.Add(open);
            }
            var remove = new MenuFlyoutItem { Text = "Remove tracking", Icon = DetailsTheme.Icon(Icons.Trash2) };
            remove.Click += (_, _) =>
            {
                confirmed.Visibility = Visibility.Collapsed;
                removal.Visibility = Visibility.Visible;
            };
            menu.Items.Add(remove);
            return menu;
        }

        private Grid FieldsRow(TrackRow row)
        {
            var fields = new Grid { ColumnSpacing = Tz.Space.Small };
            fields.ColumnDefinitions.Add(new ColumnDefinition());
            fields.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto, MinWidth = Tz.Measure.Tiny + (2 * Tz.Size.ControlSmall) });
            fields.ColumnDefinitions.Add(new ColumnDefinition());
            foreach (var field in (FrameworkElement[])[StatusControl(row), ProgressControl(row), ScoreControl(row)])
            {
                Grid.SetColumn(field, fields.Children.Count);
                fields.Children.Add(field);
            }
            return fields;
        }

        private static void AddNames(StackPanel names, string name, string state)
        {
            names.Children.Add(new TextBlock { Text = name, Style = (Style)Application.Current.Resources["TzBodyStrong"], TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 });
            if (state.Length > 0)
            {
                names.Children.Add(new TextBlock { Text = state, Style = (Style)Application.Current.Resources["TzCaption"], Foreground = Theme.Brush("TzTextSecondary"), TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 });
            }
        }

        private FrameworkElement StatusControl(TrackRow row)
        {
            if (!row.CanEditStatus || row.StatusOptions.Count == 0)
            {
                var fallback = row.StatusLabel.Length > 0 ? row.StatusLabel : "Status " + row.StatusValue;
                return PlainText(row.SyncId, "status", fallback);
            }
            var label = new TextBlock { Text = row.StatusLabel, VerticalAlignment = VerticalAlignment.Center };
            var chip = ChipDropDown();
            chip.Content = label;
            AutomationProperties.SetName(chip, "Status on " + row.TrackerName);
            var menu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedLeft };
            foreach (var option in row.StatusOptions)
            {
                var item = new MenuFlyoutItem { Text = option.Label };
                item.Click += (_, _) => _ = Log.Guard("tracking-status", async () =>
                {
                    await vm!.SetStatusAsync(row.SyncId, option.Value);
                });
                menu.Items.Add(item);
            }
            chip.Flyout = menu;
            Store(row.SyncId, entry => entry with { StatusText = label });
            return chip;
        }

        private FrameworkElement ProgressControl(TrackRow row)
        {
            if (!row.CanEditProgress)
            {
                return PlainText(row.SyncId, "progress", ProgressLabel(row));
            }
            var minus = StepButton(Icons.Minus, "Decrease chapters read on " + row.TrackerName);
            var plus = StepButton(Icons.Plus, "Increase chapters read on " + row.TrackerName);
            var text = new TextBlock { Text = ProgressLabel(row), VerticalAlignment = VerticalAlignment.Center };
            var edit = new Button
            {
                Content = text,
                Style = (Style)Application.Current.Resources["TzGhostButton"],
                Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0),
                MinHeight = Tz.Size.ControlSmall,
                CornerRadius = Design.Tz.Radius("TzControlRadius"),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            };
            AutomationProperties.SetName(edit, "Chapters read on " + row.TrackerName);
            edit.Click += (_, _) => BeginProgressEdit(row, edit, text);
            minus.Click += (_, _) => _ = Log.Guard("tracking-progress", async () =>
            {
                await vm!.SetProgressAsync(row.SyncId, vm.Rows.First(r => r.SyncId == row.SyncId).Progress - 1);
            });
            plus.Click += (_, _) => _ = Log.Guard("tracking-progress", async () =>
            {
                await vm!.SetProgressAsync(row.SyncId, vm.Rows.First(r => r.SyncId == row.SyncId).Progress + 1);
            });
            var stepper = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Tiny };
            stepper.Children.Add(minus);
            stepper.Children.Add(edit);
            stepper.Children.Add(plus);
            Store(row.SyncId, entry => entry with { ProgressText = text, ProgressHost = edit });
            stepper.HorizontalAlignment = HorizontalAlignment.Center;
            return stepper;
        }

        private void BeginProgressEdit(TrackRow row, Button host, TextBlock text)
        {
            var box = new NumberBox
            {
                Value = vm!.Rows.First(r => r.SyncId == row.SyncId).Progress,
                Minimum = 0,
                SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Hidden,
                Width = Tz.Measure.Tiny,
                MinHeight = Tz.Size.ControlSmall,
                VerticalAlignment = VerticalAlignment.Center,
            };
            AutomationProperties.SetName(box, "Chapters read");
            host.Content = box;
            _ = box.Focus(FocusState.Programmatic);
            box.KeyDown += (_, e) =>
            {
                if (e.Key == VirtualKey.Enter)
                {
                    e.Handled = true;
                    CommitProgress(row, host, text, box);
                }
            };
            box.LostFocus += (_, _) => CommitProgress(row, host, text, box);
        }

        private void CommitProgress(TrackRow row, Button host, TextBlock text, NumberBox box)
        {
            if (!ReferenceEquals(host.Content, box))
            {
                return;
            }
            var value = box.Value;
            host.Content = text;
            RefreshRow(row.SyncId);
            _ = Log.Guard("tracking-progress", async () =>
            {
                await vm!.SetProgressAsync(row.SyncId, value);
            });
        }

        private FrameworkElement ScoreControl(TrackRow row)
        {
            if (!row.CanEditScore)
            {
                return PlainText(row.SyncId, "score", ScoreLabel(row));
            }
            if (row.MaxScore > 0)
            {
                var label = new TextBlock { Text = ScoreLabel(row), VerticalAlignment = VerticalAlignment.Center };
                var chip = ChipDropDown();
                chip.Content = label;
                AutomationProperties.SetName(chip, "Score on " + row.TrackerName);
                var menu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedLeft };
                foreach (var option in row.ScoreOptions)
                {
                    var item = new MenuFlyoutItem { Text = "Score " + option.Label };
                    var picked = option.Value;
                    item.Click += (_, _) => _ = Log.Guard("tracking-score", async () =>
                    {
                        await vm!.SetScoreAsync(row.SyncId, picked);
                    });
                    menu.Items.Add(item);
                }
                chip.Flyout = menu;
                Store(row.SyncId, entry => entry with { ScoreText = label });
                return chip;
            }
            var text = new TextBlock { Text = ScoreLabel(row), VerticalAlignment = VerticalAlignment.Center };
            var edit = new Button
            {
                Content = text,
                Style = (Style)Application.Current.Resources["TzGhostButton"],
                Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0),
                MinHeight = Tz.Size.ControlSmall,
                CornerRadius = Design.Tz.Radius("TzControlRadius"),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            };
            AutomationProperties.SetName(edit, "Score on " + row.TrackerName);
            edit.Click += (_, _) => BeginScoreEdit(row, edit, text);
            Store(row.SyncId, entry => entry with { ScoreText = text, ScoreHost = edit });
            return edit;
        }

        private void BeginScoreEdit(TrackRow row, Button host, TextBlock text)
        {
            var box = new NumberBox
            {
                Value = vm!.Rows.First(r => r.SyncId == row.SyncId).Score,
                Minimum = 0,
                SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Hidden,
                Width = Tz.Measure.Tiny,
                MinHeight = Tz.Size.ControlSmall,
                VerticalAlignment = VerticalAlignment.Center,
            };
            AutomationProperties.SetName(box, "Score");
            host.Content = box;
            _ = box.Focus(FocusState.Programmatic);
            box.KeyDown += (_, e) =>
            {
                if (e.Key == VirtualKey.Enter)
                {
                    e.Handled = true;
                    CommitScore(row, host, text, box);
                }
            };
            box.LostFocus += (_, _) => CommitScore(row, host, text, box);
        }

        private void CommitScore(TrackRow row, Button host, TextBlock text, NumberBox box)
        {
            if (!ReferenceEquals(host.Content, box))
            {
                return;
            }
            var value = box.Value;
            host.Content = text;
            RefreshRow(row.SyncId);
            _ = Log.Guard("tracking-score", async () =>
            {
                await vm!.SetScoreAsync(row.SyncId, value);
            });
        }

        private FrameworkElement PlainText(int syncId, string field, string text)
        {
            var caption = new TextBlock { Text = text, Style = (Style)Application.Current.Resources["TzCaption"], Foreground = Theme.Brush("TzTextSecondary"), VerticalAlignment = VerticalAlignment.Center };
            var host = new Border { Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0), Child = caption };
            Store(syncId, entry => field switch
            {
                "status" => entry with { StatusText = caption, StatusChip = null, StatusCaption = caption },
                "progress" => entry with { ProgressText = caption, ProgressHost = host },
                _ => entry with { ScoreText = caption, ScoreHost = host },
            });
            return host;
        }

        private void Store(int syncId, Func<CardControls, CardControls> edit)
        {
            controls[syncId] = edit(controls.GetValueOrDefault(syncId, new CardControls(syncId)));
        }

        private void RefreshRow(int syncId)
        {
            if (vm is null || !controls.TryGetValue(syncId, out var entry) || vm.Rows.FirstOrDefault(r => r.SyncId == syncId) is not { } row)
            {
                return;
            }
            var statusText = row.StatusLabel.Length > 0 ? row.StatusLabel : "Status " + row.StatusValue;
            entry.StatusText?.Text = statusText;
            if (entry.ProgressHost is not Button { Content: NumberBox })
            {
                entry.ProgressText?.Text = ProgressLabel(row);
            }
            if (entry.ScoreHost is not Button { Content: NumberBox })
            {
                entry.ScoreText?.Text = ScoreLabel(row);
            }
        }

        private Grid ServiceRow(int trackerId, string name, string state, params Button?[] actions)
        {
            var head = Head3();
            // The same edges as the cards above, border included.
            head.Padding = new Thickness(Tz.Space.Medium + Tz.Space.Hairline, Tz.Space.Small, Tz.Space.Medium + Tz.Space.Hairline, Tz.Space.Small);
            head.Children.Add(TrackerLogo.Tile(trackerId, name));
            var names = new StackPanel { Margin = new Thickness(Tz.Space.Small, 0, Tz.Space.Medium, 0), VerticalAlignment = VerticalAlignment.Center };
            AddNames(names, name, state);
            Grid.SetColumn(names, 1);
            head.Children.Add(names);
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small, VerticalAlignment = VerticalAlignment.Center };
            foreach (var action in actions)
            {
                if (action is not null)
                {
                    buttons.Children.Add(action);
                }
            }
            Grid.SetColumn(buttons, 2);
            head.Children.Add(buttons);
            return head;
        }

        private static Button RowAction(string text, string name, string where, Func<Task> run)
        {
            var button = ControlSize.List(new Button { Content = text, Style = (Style)Application.Current.Resources["TzTonalButton"] });
            AutomationProperties.SetName(button, name);
            button.Click += (_, _) => _ = Log.Guard(where, run);
            return button;
        }

        private static Button? OpenAction(string trackerName, string? url)
        {
            if (url is null)
            {
                return null;
            }
            var open = RowAction("Open", "Open on " + trackerName, "autotrack-open", async () =>
            {
                Log.Trail("autotrack-open " + url);
                if (!DevHarness.Active)
                {
                    await Launcher.LaunchUriAsync(new Uri(url));
                }
            });
            ToolTipService.SetToolTip(open, url);
            return open;
        }

        private Grid LinkCard(TrackerLinkRow link) =>
            ServiceRow(link.TrackerId, link.TrackerName, link.State,
                OpenAction(link.TrackerName, link.Url),
                RowAction("Link", "Link " + link.TrackerName, "tracking-link", () => ShowSearchAsync(link.TrackerId, link.TrackerName)));

        private Grid SignInRow(TrackerLinkRow link, ITracker tracker)
        {
            var signIn = RowAction("Sign in", "Sign in to " + link.TrackerName, "tracking-sign-in", () => SignInAsync(tracker));
            return ServiceRow(link.TrackerId, link.TrackerName, link.State, OpenAction(link.TrackerName, link.Url), signIn);
        }

        private async Task SignInAsync(ITracker tracker)
        {
            if (body?.Tag is not Flyout { Target: { } target })
            {
                return;
            }
            await TrackerSignIn.SignInAsync(target.XamlRoot, tracker);
            await vm!.LoadAsync(title());
            FocusFirst();
        }

        private Grid OpenRow(OpenLinkRow link) =>
            ServiceRow(link.TrackerId, link.TrackerName, AppHost.PhonePaired ? "Link it on your phone" : "Not on Windows yet", OpenAction(link.TrackerName, link.Url));

        private Grid CardShell() =>
            new()
            {
                Padding = new Thickness(Tz.Space.Medium),
                CornerRadius = Design.Tz.Radius("TzCardRadius"),
                Background = Theme.Brush("TzCardBackground"),
                BorderBrush = Theme.Brush("TzStroke"),
                BorderThickness = new Thickness(Tz.Space.Hairline),
            };

        private DropDownButton ChipDropDown() => new()
        {
            MinWidth = Tz.Measure.Tiny,
            MinHeight = Tz.Size.ControlSmall,
            Padding = new Thickness(Tz.Space.Small, 0, Tz.Space.Compact, 0),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Center,
            Background = Theme.Brush("TzTonalFill"),
            BorderThickness = new Thickness(0),
            CornerRadius = Design.Tz.Radius("TzControlRadius"),
            FontSize = Tz.Type.Small,
            FontWeight = FontWeights.SemiBold,
        };

        private Button StepButton(string glyph, string name)
        {
            var step = new Button
            {
                Content = new FontIcon { Glyph = glyph, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Tiny },
                Style = (Style)Application.Current.Resources["TzIconButton"],
                Width = Tz.Size.ControlSmall,
                Height = Tz.Size.ControlSmall,
                CornerRadius = Design.Tz.Radius("TzControlRadius"),
            };
            AutomationProperties.SetName(step, name);
            return step;
        }

        private static string ProgressLabel(TrackRow row) =>
            "Ch. " + Format(row.Progress) + (row.Total > 0 ? " / " + row.Total : string.Empty);

        private static string ScoreLabel(TrackRow row) =>
            "Score " + row.ScoreText;

        private static string Format(double value) => value.ToString("0.#");

        private async Task ShowSearchAsync(int trackerId, string trackerName)
        {
            searchTrackerId = trackerId;
            searchTrackerName = trackerName;
            searchText.Text = "Search on " + trackerName;
            searchBox.PlaceholderText = "Search " + trackerName;
            searchBox.Text = vm!.Title;
            searchError.Visibility = Visibility.Collapsed;
            resultsHost.Children.Clear();
            await fade.Swap(viewCards, viewSearch);
            _ = searchBox.Focus(FocusState.Programmatic);
        }

        private async Task ShowCardsAsync()
        {
            RebuildCards();
            await fade.Swap(viewSearch, viewCards);
            FocusFirst();
        }

        private async Task SubmitAsync()
        {
            var query = searchBox.Text.Trim();
            if (query.Length == 0 || vm is null)
            {
                return;
            }
            searchError.Visibility = Visibility.Collapsed;
            resultsHost.Children.Clear();
            resultsHost.Children.Add(new ProgressRing { IsActive = true, Width = Tz.Size.Badge, Height = Tz.Size.Badge, HorizontalAlignment = HorizontalAlignment.Left });
            IReadOnlyList<TrackSearchResult> found;
            try
            {
                found = await vm.SearchAsync(searchTrackerId, query);
            }
            catch (Exception error) when (error is HttpRequestException or TrackerSignInException or OperationCanceledException)
            {
                resultsHost.Children.Clear();
                searchError.Text = "Search failed: " + error.Message;
                searchError.Visibility = Visibility.Visible;
                return;
            }
            resultsHost.Children.Clear();
            if (found.Count == 0)
            {
                resultsHost.Children.Add(new TextBlock { Text = "No matches.", Style = (Style)Application.Current.Resources["TzCaption"] });
                return;
            }
            foreach (var result in found.Take(8))
            {
                resultsHost.Children.Add(ResultRow(result));
            }
        }

        private Button ResultRow(TrackSearchResult result)
        {
            var content = new Grid { ColumnSpacing = Tz.Space.Small };
            content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var cover = new CoverImage { Url = result.CoverUrl, DecodeWidth = 96, Width = Tz.Layout.MiniCover, Height = Tz.Layout.MiniCoverHeight };
            content.Children.Add(cover);
            var texts = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            texts.Children.Add(new TextBlock { Text = result.Title, Style = (Style)Application.Current.Resources["TzBody"], TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 });
            var detail = result.TotalChapters > 0 ? result.TotalChapters + " chapters" : (result.Summary ?? string.Empty).Replace('\n', ' ');
            if (detail.Length > 0)
            {
                texts.Children.Add(new TextBlock { Text = detail, Style = (Style)Application.Current.Resources["TzCaption"], Foreground = Theme.Brush("TzTextSecondary"), TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 });
            }
            Grid.SetColumn(texts, 1);
            content.Children.Add(texts);
            var pick = new Button
            {
                Content = content,
                Style = (Style)Application.Current.Resources["TzRowButton"],
                Padding = new Thickness(Tz.Space.Small, Tz.Space.XSmall, Tz.Space.Small, Tz.Space.XSmall),
                Margin = new Thickness(0, Tz.Space.XSmall, 0, 0),
            };
            AutomationProperties.SetName(pick, "Track as " + result.Title);
            pick.Click += (_, _) => _ = Log.Guard("tracking-bind", async () =>
            {
                pick.IsEnabled = false;
                vm!.HighestRead = highestRead();
                await vm.BindAsync(searchTrackerId, result);
                Toasts.Show("Tracking on " + searchTrackerName, result.Title, Icons.Check, seconds: 3);
                await ShowCardsAsync();
            });
            return pick;
        }

        private void FocusFirst() => FocusCard(null);

        private void FocusCard(string? name)
        {
            if ((Focusables(viewCards).FirstOrDefault(c => name is { Length: > 0 } && AutomationProperties.GetName(c) == name) ?? FirstFocusable(viewCards)) is { } control)
            {
                _ = control.Focus(FocusState.Programmatic);
            }
        }

        private Control? Focused() => body?.XamlRoot is { } root ? FocusManager.GetFocusedElement(root) as Control : null;

        public void ReturnFocus()
        {
            // Closed before it was fully open, it has no owner noted yet.
            if (body?.Tag is Flyout { Target: { } target })
            {
                _ = target.Focus(FocusState.Programmatic);
            }
        }

        private void OnKeyDown(object sender, KeyRoutedEventArgs e)
        {
            if (e.Key != VirtualKey.Tab)
            {
                return;
            }
            var scope = viewSearch.Visibility == Visibility.Visible ? viewSearch : viewCards;
            var focusable = Focusables(scope).ToList();
            if (focusable.Count == 0)
            {
                return;
            }
            var current = Focused();
            var index = current is null ? -1 : focusable.IndexOf(current);
            var shift = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(CoreVirtualKeyStates.Down);
            var next = shift
                ? focusable[(index - 1 + focusable.Count) % focusable.Count]
                : focusable[(index + 1) % focusable.Count];
            e.Handled = true;
            _ = next.Focus(FocusState.Programmatic);
        }

        private static Control? FirstFocusable(DependencyObject root)
        {
            foreach (var control in Focusables(root))
            {
                return control;
            }
            return null;
        }

        private static IEnumerable<Control> Focusables(DependencyObject root)
        {
            var count = VisualTreeHelper.GetChildrenCount(root);
            for (var i = 0; i < count; i++)
            {
                var child = VisualTreeHelper.GetChild(root, i);
                if (child is Control { IsTabStop: true, IsEnabled: true, Visibility: Visibility.Visible, ActualHeight: > 0 } control
                    && control.Opacity > 0)
                {
                    yield return control;
                }
                foreach (var nested in Focusables(child))
                {
                    yield return nested;
                }
            }
        }

        private static Grid Head3()
        {
            var head = new Grid();
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            return head;
        }

        private sealed record CardControls(int SyncId)
        {
            public TextBlock? StatusText { get; init; }
            public DropDownButton? StatusChip { get; init; }
            public TextBlock? StatusCaption { get; init; }
            public TextBlock? ProgressText { get; init; }
            public FrameworkElement? ProgressHost { get; init; }
            public TextBlock? ScoreText { get; init; }
            public DropDownButton? ScoreChip { get; init; }
            public FrameworkElement? ScoreHost { get; init; }
        }

        private sealed class Fade
        {
            public async Task Swap(UIElement from, UIElement to)
            {
                if (from != to && from.Visibility == Visibility.Visible)
                {
                    from.Opacity = 0;
                    await Task.Delay(160);
                    from.Visibility = Visibility.Collapsed;
                }
                to.Visibility = Visibility.Visible;
                to.Opacity = 0;
                await Task.Delay(16);
                to.Opacity = 1;
            }
        }
    }
}
