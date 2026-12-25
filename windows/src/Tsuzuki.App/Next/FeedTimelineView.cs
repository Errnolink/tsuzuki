using System.Collections.ObjectModel;
using System.Collections.Specialized;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Data;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Next;

public sealed class FeedGroup : List<FeedCardItem>
{
    public FeedGroup(string header, bool today, int titles, int chapters, IReadOnlyList<long> unreadIds, IEnumerable<FeedCardItem> items)
        : base(items)
    {
        Header = header;
        Today = today;
        Titles = titles;
        Chapters = chapters;
        UnreadIds = unreadIds;
    }

    public string Header { get; }

    public bool Today { get; }

    public int Titles { get; }

    public int Chapters { get; }

    public IReadOnlyList<long> UnreadIds { get; }

    public string CountLabel
    {
        get
        {
            var titles = Titles == 1 ? "1 title" : $"{Titles} titles";
            return $"{titles}, {(Chapters == 1 ? "1 ch." : $"{Chapters} ch.")}";
        }
    }

    public string Signature => $"{Header}|{Today}|{Titles}|{Chapters}|{UnreadIds.Count}|{string.Join(";", this.Select(i => i.Signature))}";

    public override string ToString() => Header;
}

public sealed partial class FeedTimelineView : Grid
{
    private const string Presentation = "xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation'";
    private static double RailCenter => Design.Tz.Size.Badge / 2;
    private static double CardIndent => Design.Tz.Space.Block;

    private static readonly DataTemplate SlotTemplate = (DataTemplate)XamlReader.Load($"<DataTemplate {Presentation}><Grid Margin='{CardIndent},0,0,10'/></DataTemplate>");

    private static readonly ItemsPanelTemplate PanelTemplate = (ItemsPanelTemplate)XamlReader.Load(
        $"<ItemsPanelTemplate {Presentation}><ItemsStackPanel Orientation='Vertical' AreStickyGroupHeadersEnabled='False'/></ItemsPanelTemplate>");

    private static readonly Style HeaderItemStyle = (Style)XamlReader.Load($"""
        <Style {Presentation} TargetType='ListViewHeaderItem'>
          <Setter Property='Margin' Value='0'/>
          <Setter Property='Padding' Value='0'/>
          <Setter Property='MinHeight' Value='0'/>
          <Setter Property='HorizontalContentAlignment' Value='Stretch'/>
          <Setter Property='Template'>
            <Setter.Value>
              <ControlTemplate TargetType='ListViewHeaderItem'>
                <ContentPresenter Content='{"{"}TemplateBinding Tag{"}"}' HorizontalAlignment='Stretch' HorizontalContentAlignment='Stretch' />
              </ControlTemplate>
            </Setter.Value>
          </Setter>
        </Style>
        """);

    private static readonly Style ContainerStyle = (Style)XamlReader.Load($"""
        <Style {Presentation} TargetType='ListViewItem'>
          <Setter Property='Margin' Value='0'/>
          <Setter Property='Padding' Value='0'/>
          <Setter Property='MinWidth' Value='0'/>
          <Setter Property='MinHeight' Value='0'/>
          <Setter Property='HorizontalContentAlignment' Value='Stretch'/>
          <Setter Property='VerticalContentAlignment' Value='Stretch'/>
        </Style>
        """);

    private readonly CollectionViewSource source = new() { IsSourceGrouped = true };
    private readonly ListView list;
    private readonly LiveFeedGroups live = [];
    private readonly Dictionary<DependencyObject, FeedCard> cardByContainer = [];
    private readonly Dictionary<ListViewBaseHeaderItem, DayHeader> headers = [];
    private readonly Dictionary<ListViewBaseHeaderItem, string> headerKeys = [];
    private readonly Dictionary<string, FeedGroup> latest = [];
    private IReadOnlyList<string> signature = [];
    private ScrollViewer? scroller;

    public FeedTimelineView()
    {
        var rail = new Rectangle
        {
            Width = Design.Tz.Size.Rule,
            Fill = Brush("TzStrokeStrong"),
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Stretch,
            Margin = new Thickness(RailCenter - 1, 0, 0, 0),
            IsHitTestVisible = false,
        };
        list = new ListView
        {
            SelectionMode = ListViewSelectionMode.None,
            ItemTemplate = SlotTemplate,
            ItemsPanel = PanelTemplate,
            ItemContainerStyle = ContainerStyle,
            ItemContainerTransitions = Tsuzuki.App.Design.ListMotion.ItemTransitions(),
            Padding = new Thickness(0, 0, Design.Tz.Space.Large, Design.Tz.Space.Small),
            TabNavigation = KeyboardNavigationMode.Once,
        };
        list.GroupStyle.Add(new GroupStyle { HidesIfEmpty = true, HeaderContainerStyle = HeaderItemStyle });
        source.Source = live;
        list.ItemsSource = source.View;
        list.ContainerContentChanging += OnContainerChanging;
        list.ChoosingGroupHeaderContainer += OnChoosingHeader;
        list.Loaded += (_, _) => scroller ??= FindDescendant<ScrollViewer>(list);
        AutomationProperties.SetName(list, "New chapters by day");
        Children.Add(rail);
        Children.Add(list);
    }

    public event EventHandler<(FeedCardItem Item, FeedChipItem Chip, FrameworkElement Origin)>? ChipInvoked;

    public event EventHandler<(FeedCardItem Item, FrameworkElement? Cover)>? DetailsInvoked;

    public event EventHandler<(FeedCardItem Item, IReadOnlyList<long> UnreadIds)>? CardMarkRead;

    public event EventHandler<FeedGroup>? DayMarkRead;

    public int Count { get; private set; }

    public bool Present(IReadOnlyList<FeedGroup> groups)
    {
        var next = groups.SelectMany(g => g.Select(i => i.Signature).Prepend(g.Signature)).ToList();
        Count = groups.Sum(g => g.Count);
        if (next.SequenceEqual(signature))
        {
            return false;
        }
        var scroll = scroller ?? FindDescendant<ScrollViewer>(list);
        var offset = scroll?.VerticalOffset ?? 0;
        signature = next;
        foreach (var group in groups)
        {
            latest[group.Header] = group;
        }
        var current = live.Select(g => new GroupSnapshot<FeedCardItem>(g.Key, g.ToList())).ToList();
        var target = groups.Select(g => new GroupSnapshot<FeedCardItem>(g.Header, g.ToList())).ToList();
        var changes = Tsuzuki.Presentation.GroupedMotion.Patch(current, target, item => item.Signature);
        var pools = groups.ToDictionary(g => g.Header, g => g.ToLookup(item => item.Signature));
        var animate = live.Count > 0;
        if (!animate)
        {
            live.Silent = true;
            foreach (var group in live)
            {
                group.Silent = true;
            }
        }
        ApplyChanges(changes, pools);
        if (!animate)
        {
            foreach (var group in live)
            {
                group.Silent = false;
            }
            live.Silent = false;
            live.Reset();
        }
        if (animate)
        {
            foreach (var (container, header) in headers)
            {
                if (headerKeys.TryGetValue(container, out var key) && latest.TryGetValue(key, out var group))
                {
                    header.Bind(group);
                }
            }
            if (scroll is not null && offset > 0)
            {
                list.UpdateLayout();
                scroll.ChangeView(null, offset, null, true);
            }
        }
        return true;
    }

    private void ApplyChanges(IReadOnlyList<Tsuzuki.Presentation.ListChange> changes, Dictionary<string, ILookup<string, FeedCardItem>> pools)
    {
        foreach (var change in changes)
        {
            switch (change.Kind)
            {
                case Tsuzuki.Presentation.ListChangeKind.GroupInsert:
                    live.Insert(Math.Min(change.Index, live.Count), new LiveFeedGroup(change.GroupKey));
                    break;
                case Tsuzuki.Presentation.ListChangeKind.GroupRemove:
                    var groupIndex = IndexOfKey(change.GroupKey);
                    if (groupIndex >= 0)
                    {
                        live.RemoveAt(groupIndex);
                    }
                    break;
                case Tsuzuki.Presentation.ListChangeKind.GroupMove:
                    if (change.FromIndex < live.Count && change.Index < live.Count)
                    {
                        live.Move(change.FromIndex, change.Index);
                    }
                    break;
                case Tsuzuki.Presentation.ListChangeKind.ItemAdd:
                    if (GroupOf(change.GroupKey) is { } addGroup && pools.TryGetValue(change.GroupKey, out var pool) && pool[change.ItemSignature].FirstOrDefault() is { } added && change.Index <= addGroup.Count)
                    {
                        addGroup.Insert(change.Index, added);
                    }
                    break;
                case Tsuzuki.Presentation.ListChangeKind.ItemRemove:
                    if (GroupOf(change.GroupKey) is { } removeGroup && change.Index < removeGroup.Count && removeGroup[change.Index].Signature == change.ItemSignature)
                    {
                        removeGroup.RemoveAt(change.Index);
                    }
                    break;
                case Tsuzuki.Presentation.ListChangeKind.ItemMove:
                    if (GroupOf(change.GroupKey) is { } moveGroup && change.FromIndex < moveGroup.Count && change.Index < moveGroup.Count)
                    {
                        moveGroup.Move(change.FromIndex, change.Index);
                    }
                    break;
            }
        }
    }

    private LiveFeedGroup? GroupOf(string key) => live.FirstOrDefault(g => g.Key == key);

    private int IndexOfKey(string key)
    {
        for (var i = 0; i < live.Count; i++)
        {
            if (live[i].Key == key)
            {
                return i;
            }
        }
        return -1;
    }

    public IEnumerable<FrameworkElement> CoversOf(long mangaId) =>
        cardByContainer.Values.Where(c => c.Item?.MangaId == mangaId).Select(c => c.CoverElement);

    private void OnChoosingHeader(ListViewBase sender, ChoosingGroupHeaderContainerEventArgs args)
    {
        var container = args.GroupHeaderContainer ?? new ListViewHeaderItem { Style = HeaderItemStyle };
        if (!headers.TryGetValue(container, out var header))
        {
            header = new DayHeader();
            header.MarkRead += (_, group) => DayMarkRead?.Invoke(this, group);
            headers[container] = header;
            container.Tag = header.Root;
        }
        if (args.Group is LiveFeedGroup { Key: var key } && latest.TryGetValue(key, out var group))
        {
            headerKeys[container] = key;
            header.Bind(group);
        }
        args.GroupHeaderContainer = container;
    }

    private void OnContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.ItemContainer is not { } container || container.ContentTemplateRoot is not Grid slot)
        {
            return;
        }
        if (!cardByContainer.TryGetValue(container, out var card))
        {
            card = new FeedCard();
            slot.Children.Add(card);
            cardByContainer[container] = card;
            card.ChipInvoked += (_, e) => ChipInvoked?.Invoke(this, e);
            card.OpenDetails += (_, item) => DetailsInvoked?.Invoke(this, (item, card.CoverElement));
            card.MarkRead += (_, item) => CardMarkRead?.Invoke(this, (item, item.UnreadChapterIds));
            slot.Children.Add(new Rectangle
            {
                Width = CardIndent - RailCenter,
                Height = Design.Tz.Size.Rule,
                Fill = Brush("TzStrokeStrong"),
                HorizontalAlignment = HorizontalAlignment.Left,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(RailCenter - CardIndent, 0, 0, 0),
                IsHitTestVisible = false,
            });
        }
        if (args.InRecycleQueue || args.Item is not FeedCardItem item)
        {
            return;
        }
        card.Bind(item);
        AutomationProperties.SetName(container, item.AccessibleName);
    }

    private sealed class DayHeader
    {
        private readonly Ellipse ring = new() { Width = Design.Tz.Size.Badge, Height = Design.Tz.Size.Badge, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        private readonly Ellipse dot = new() { HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        private readonly TextBlock day = new() { Style = StyleOf("TzSubtitle"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(CardIndent - 2 * RailCenter + 2, 0, 0, 0) };
        private readonly TextBlock counts = new()
        {
            Style = StyleOf("TzCaption"),
            Foreground = Brush("TextFillColorSecondaryBrush"),
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(Design.Tz.Space.Small, Design.Tz.Space.Tiny, Design.Tz.Space.Medium, 0),
        };
        private readonly HyperlinkButton mark = new()
        {
            Content = "Mark read",
            FontSize = Design.Tz.Type.Small,
            Padding = new Thickness(Design.Tz.Space.Small, Design.Tz.Space.XSmall, Design.Tz.Space.Small, Design.Tz.Space.XSmall),
            VerticalAlignment = VerticalAlignment.Center,
        };
        private FeedGroup? group;

        public DayHeader()
        {
            var dotHost = new Grid { Width = 2 * RailCenter, VerticalAlignment = VerticalAlignment.Stretch };
            dotHost.Children.Add(new Rectangle
            {
                Width = Design.Tz.Size.Rule,
                Fill = Brush("TzStrokeStrong"),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Stretch,
                IsHitTestVisible = false,
            });
            dotHost.Children.Add(ring);
            dotHost.Children.Add(dot);
            Root = new Grid
            {
                Padding = new Thickness(0, Design.Tz.Space.Medium, 0, Design.Tz.Space.Small),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                ColumnDefinitions =
                {
                    new ColumnDefinition { Width = GridLength.Auto },
                    new ColumnDefinition { Width = GridLength.Auto },
                    new ColumnDefinition { Width = GridLength.Auto },
                    new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) },
                    new ColumnDefinition { Width = GridLength.Auto },
                },
            };
            Grid.SetColumn(dotHost, 0);
            Root.Children.Add(dotHost);
            Grid.SetColumn(day, 1);
            Root.Children.Add(day);
            Grid.SetColumn(counts, 2);
            Root.Children.Add(counts);
            Grid.SetColumn(mark, 4);
            Root.Children.Add(mark);
            mark.Click += (_, _) =>
            {
                if (group is { UnreadIds.Count: > 0 } g)
                {
                    MarkRead?.Invoke(this, g);
                }
            };
            AutomationProperties.SetHeadingLevel(day, Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel.Level2);
        }

        public event EventHandler<FeedGroup>? MarkRead;

        public Grid Root { get; }

        public void Bind(FeedGroup value)
        {
            group = value;
            day.Text = value.Header;
            counts.Text = value.CountLabel;
            dot.Width = value.Today ? 12 : 8;
            dot.Height = value.Today ? 12 : 8;
            dot.Fill = Brush(value.Today ? "AccentFillColorDefaultBrush" : "TextFillColorTertiaryBrush");
            ring.Fill = Brush("TzAccentSoft");
            ring.Visibility = value.Today ? Visibility.Visible : Visibility.Collapsed;
            mark.Visibility = value.UnreadIds.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            AutomationProperties.SetName(Root, $"{value.Header}, {value.CountLabel}");
        }
    }

    private static T? FindDescendant<T>(DependencyObject start) where T : DependencyObject
    {
        var count = VisualTreeHelper.GetChildrenCount(start);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(start, i);
            if (child is T found)
            {
                return found;
            }
            var nested = FindDescendant<T>(child);
            if (nested is not null)
            {
                return nested;
            }
        }
        return default;
    }

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    private static Style StyleOf(string key) => (Style)Application.Current.Resources[key];

    private sealed class LiveFeedGroup(string key) : ObservableCollection<FeedCardItem>
    {
        public string Key { get; } = key;

        public bool Silent { get; set; }

        protected override void InsertItem(int index, FeedCardItem item)
        {
            if (Silent)
            {
                Items.Insert(index, item);
                return;
            }
            base.InsertItem(index, item);
        }

        protected override void RemoveItem(int index)
        {
            if (Silent)
            {
                Items.RemoveAt(index);
                return;
            }
            base.RemoveItem(index);
        }

        protected override void MoveItem(int oldIndex, int newIndex)
        {
            if (Silent)
            {
                var item = Items[oldIndex];
                Items.RemoveAt(oldIndex);
                Items.Insert(newIndex, item);
                return;
            }
            base.MoveItem(oldIndex, newIndex);
        }
    }

    private sealed class LiveFeedGroups : ObservableCollection<LiveFeedGroup>
    {
        public bool Silent { get; set; }

        public void Reset() => OnCollectionChanged(new NotifyCollectionChangedEventArgs(NotifyCollectionChangedAction.Reset));

        protected override void InsertItem(int index, LiveFeedGroup item)
        {
            if (Silent)
            {
                Items.Insert(index, item);
                return;
            }
            base.InsertItem(index, item);
        }

        protected override void RemoveItem(int index)
        {
            if (Silent)
            {
                Items.RemoveAt(index);
                return;
            }
            base.RemoveItem(index);
        }

        protected override void MoveItem(int oldIndex, int newIndex)
        {
            if (Silent)
            {
                var item = Items[oldIndex];
                Items.RemoveAt(oldIndex);
                Items.Insert(newIndex, item);
                return;
            }
            base.MoveItem(oldIndex, newIndex);
        }
    }
}
