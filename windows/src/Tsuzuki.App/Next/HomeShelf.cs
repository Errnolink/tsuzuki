using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Tsuzuki.App.Design;
using Windows.System;

namespace Tsuzuki.App.Next;

public sealed partial class HomeShelf : StackPanel
{
    private readonly ScrollView scroller;
    private readonly Button previous;
    private readonly Button forward;
    private bool hovered;
    private double bleed;
    private double wheelTarget;
    private bool wheelPending;
    // How far the row runs past the page's right gutter, so the next item shows at the window edge.
    public double Bleed
    {
        get => bleed;
        set
        {
            if (bleed == value)
            {
                return;
            }
            bleed = value;
            scroller.Margin = new Thickness(0, 0, -value, 0);
            Row.Padding = new Thickness(0, Tz.Space.XSmall, value, Tz.Space.XSmall);
        }
    }

    private void SizeItems()
    {
        var available = scroller.ActualWidth - bleed;
        if (available <= 0 || Row.Children.Count == 0) return;
        var width = Tsuzuki.Presentation.ReaderNavigation.ShelfWidth(available, Tz.Layout.ShelfCover, Row.Spacing);
        if (!wheelPending)
        {
            wheelTarget = scroller.HorizontalOffset;
        }
        foreach (FrameworkElement item in Row.Children)
        {
            if (item.Width != width) item.Width = width;
        }
        UpdateArrows();
    }

    public HomeShelf(string title, string seeAllLabel, Func<Task> seeAll)
    {
        Spacing = Tz.Space.Compact;
        var heading = ShellTheme.Text(title, "TzSubtitle");
        var chevron = ShellTheme.Glyph(Icons.ChevronRight, Tz.Icon.Small);
        chevron.VerticalAlignment = VerticalAlignment.Center;
        var link = new HyperlinkButton
        {
            Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Compact, Children = { heading, chevron } },
            Foreground = ShellTheme.Brush("TzText"),
            MinHeight = 0,
            HorizontalAlignment = HorizontalAlignment.Left,
            Margin = new Thickness(-Tz.Space.Small, 0, 0, 0),
            Padding = new Thickness(Tz.Space.Small, Tz.Space.Hairline, Tz.Space.Small, Tz.Space.Hairline),
            BorderThickness = new Thickness(0),
        };
        AutomationProperties.SetName(link, title);
        AutomationProperties.SetHelpText(link, seeAllLabel);
        AutomationProperties.SetHeadingLevel(link, AutomationHeadingLevel.Level2);
        link.Click += (_, _) => _ = Log.Guard("home-see-all", seeAll);
        Children.Add(link);

        Row = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = Tz.Layout.ShelfGap,
            Padding = new Thickness(0, Tz.Space.XSmall, 0, Tz.Space.XSmall),
            XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled,
            TabFocusNavigation = KeyboardNavigationMode.Once,
        };
        AutomationProperties.SetName(Row, title);
        scroller = new ScrollView
        {
            Content = Row,
            ContentOrientation = ScrollingContentOrientation.Horizontal,
            HorizontalScrollMode = ScrollingScrollMode.Enabled,
            HorizontalScrollBarVisibility = ScrollingScrollBarVisibility.Hidden,
            VerticalScrollMode = ScrollingScrollMode.Disabled,
            VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Hidden,
            // Do not let a vertical wheel become horizontal shelf motion. Unhandled input
            // bubbles to the page's vertical scroller.
            IgnoredInputKinds = ScrollingInputKinds.MouseWheel,
            IsTabStop = false,
        };
        scroller.ViewChanged += (_, _) => UpdateArrows();
        scroller.SizeChanged += (_, _) => SizeItems();
        Row.SizeChanged += (_, _) => SizeItems();

        previous = Arrow(Icons.ChevronLeft, $"Scroll {title} back", HorizontalAlignment.Left, -1);
        forward = Arrow(Icons.ChevronRight, $"Scroll {title} forward", HorizontalAlignment.Right, 1);
        var body = new Grid();
        body.Children.Add(scroller);
        body.Children.Add(previous);
        body.Children.Add(forward);
        body.PointerEntered += (_, _) => { hovered = true; UpdateArrows(); };
        body.PointerExited += (_, _) => { hovered = false; UpdateArrows(); };
        body.AddHandler(PointerWheelChangedEvent, new PointerEventHandler(OnWheel), true);
        Children.Add(body);
    }

    public StackPanel Row { get; }

    private Button Arrow(string glyph, string label, HorizontalAlignment side, int direction)
    {
        var button = new Button
        {
            Width = Tz.Size.ControlSmall,
            Height = Tz.Size.ControlSmall,
            Padding = new Thickness(0),
            CornerRadius = Design.Tz.Radius("TzPillRadius"),
            HorizontalAlignment = side,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = side == HorizontalAlignment.Left ? new Thickness(-Tz.Space.Medium, 0, 0, Tz.Space.Section) : new Thickness(0, 0, -Tz.Space.Medium, Tz.Space.Section),
            Background = Tz.Floating,
            BorderBrush = ShellTheme.Brush("ControlStrokeColorDefaultBrush"),
            Content = ShellTheme.Glyph(glyph, Tz.Icon.Small),
            IsTabStop = false,
            Visibility = Visibility.Collapsed,
        };
        AutomationProperties.SetName(button, label);
        ToolTipService.SetToolTip(button, label);
        button.Click += (_, _) => Page(direction);
        return button;
    }

    private void Page(int direction)
    {
        var target = Math.Clamp(scroller.HorizontalOffset + direction * (scroller.ViewportWidth + Row.Spacing), 0, scroller.ScrollableWidth);
        wheelPending = false;
        wheelTarget = target;
        scroller.ScrollTo(target, scroller.VerticalOffset, new ScrollingScrollOptions(Motion.Reduced ? ScrollingAnimationMode.Disabled : ScrollingAnimationMode.Enabled));
    }
    internal (double Start, double Forward, double Back, double EndForward, double EndBack) ProbePaging()
    {
        var start = scroller.HorizontalOffset;
        var forward = Math.Clamp(start + scroller.ViewportWidth + Row.Spacing, 0, scroller.ScrollableWidth);
        scroller.ScrollTo(forward, scroller.VerticalOffset, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
        var back = Math.Clamp(scroller.HorizontalOffset - scroller.ViewportWidth - Row.Spacing, 0, scroller.ScrollableWidth);
        scroller.ScrollTo(back, scroller.VerticalOffset, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
        scroller.ScrollTo(scroller.ScrollableWidth, scroller.VerticalOffset, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
        var endForward = Math.Clamp(scroller.HorizontalOffset + scroller.ViewportWidth + Row.Spacing, 0, scroller.ScrollableWidth);
        scroller.ScrollTo(endForward, scroller.VerticalOffset, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
        var endBack = Math.Clamp(scroller.HorizontalOffset - scroller.ViewportWidth - Row.Spacing, 0, scroller.ScrollableWidth);
        return (start, forward, back, endForward, endBack);
    }

    private void OnWheel(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(scroller);
        var shift = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);
        var delta = point.Properties.MouseWheelDelta;
        var horizontal = point.Properties.IsHorizontalMouseWheel ? delta : 0;
        var vertical = point.Properties.IsHorizontalMouseWheel ? 0 : delta;
        var baseOffset = wheelPending ? wheelTarget : scroller.HorizontalOffset;
        var result = Tsuzuki.Presentation.ShelfWheel.Decide(vertical, horizontal, shift, baseOffset, scroller.ScrollableWidth);
        if (result.Target != Tsuzuki.Presentation.ShelfWheelTarget.Shelf)
        {
            return;
        }
        wheelTarget = result.Offset;
        wheelPending = true;
        scroller.ScrollTo(result.Offset, scroller.VerticalOffset, new ScrollingScrollOptions(Motion.Reduced ? ScrollingAnimationMode.Disabled : ScrollingAnimationMode.Enabled));
        e.Handled = true;
    }

    private void UpdateArrows()
    {
        if (wheelPending && Math.Abs(scroller.HorizontalOffset - wheelTarget) < 1)
        {
            wheelPending = false;
        }
        if (!wheelPending)
        {
            wheelTarget = scroller.HorizontalOffset;
        }
        previous.Visibility = hovered && scroller.HorizontalOffset > 1 ? Visibility.Visible : Visibility.Collapsed;
        forward.Visibility = hovered && scroller.HorizontalOffset < scroller.ScrollableWidth - 1 ? Visibility.Visible : Visibility.Collapsed;
    }
}
