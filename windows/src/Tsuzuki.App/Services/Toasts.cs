using System.Numerics;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Presentation;

namespace Tsuzuki.App;

public static class Toasts
{
    private static readonly ToastQueue Queue = new();
    private static readonly System.Diagnostics.Stopwatch Clock = System.Diagnostics.Stopwatch.StartNew();
    private static DispatcherQueueTimer? ticker;
    private static long lastTickMs;
    private const double TickMs = 100;

    static Toasts()
    {
        Queue.Expired += entry =>
        {
            if (App.MainWindow.Toasts is { } host && CardOf(host, entry) is { } card)
            {
                _ = ExitAsync(host, card);
            }
        };
    }

    public static void Show(string title, string? body = null, string? glyph = null, string? actionLabel = null, Action<FrameworkElement>? action = null, string? coverUrl = null, int seconds = 5, string? key = null)
    {
        var host = App.MainWindow.Toasts;
        var res = Application.Current.Resources;
        var row = new Grid { ColumnSpacing = Tz.Space.Medium, Padding = new Thickness(Tz.Space.Medium, Tz.Space.Medium, Tz.Space.Medium, Tz.Space.Medium) };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        FrameworkElement lead;
        if (coverUrl is not null)
        {
            lead = new Border
            {
                Width = Tz.Layout.MiniCover,
                Height = Tz.Layout.MiniCoverHeight,
                CornerRadius = Design.Tz.Radius("TzCoverRadiusSmall"),
                Child = new CoverImage { DecodeWidth = 60, Url = coverUrl },
            };
        }
        else
        {
            lead = new Border
            {
                Width = Tz.Size.Control,
                Height = Tz.Size.Control,
                CornerRadius = Design.Tz.Radius("TzPillRadius"),
                Background = Design.Theme.Brush("TzAccentSoft"),
                Child = new FontIcon { Glyph = glyph ?? Icons.Info, FontFamily = (FontFamily)res["TzIconFont"], FontSize = Tz.Icon.Large, Foreground = Design.Theme.Brush("TzAccent") },
            };
        }
        lead.VerticalAlignment = VerticalAlignment.Center;
        row.Children.Add(lead);
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = Tz.Space.Tiny };
        text.Children.Add(new TextBlock { Text = title, Style = (Style)res["TzBodyStrong"], TextWrapping = TextWrapping.Wrap, MaxLines = 2 });
        if (body is not null)
        {
            text.Children.Add(new TextBlock { Text = body, Style = (Style)res["TzCaption"], TextWrapping = TextWrapping.Wrap, MaxLines = 3 });
        }
        Grid.SetColumn(text, 1);
        row.Children.Add(text);
        Border? card = null;
        if (actionLabel is not null && action is not null)
        {
            var button = new Button { Style = (Style)res["TzAccentButton"], Content = actionLabel, VerticalAlignment = VerticalAlignment.Center, Height = Tz.Size.ControlSmall, MinHeight = 0, Padding = new Thickness(Tz.Space.Medium, 0, Tz.Space.Medium, 0), FontSize = Tz.Type.Small };
            button.Click += (_, _) =>
            {
                action(lead);
                if (card is not null)
                {
                    _ = ExitAsync(host, card);
                }
            };
            Grid.SetColumn(button, 2);
            row.Children.Add(button);
        }
        card = new Border
        {
            Width = Tz.Measure.Panel,
            CornerRadius = (CornerRadius)Application.Current.Resources["TzCardRadius"],
            Background = Design.Theme.Brush("TzElevated"),
            BorderBrush = Design.Theme.Brush("TzStrokeStrong"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Child = row,
            Shadow = new ThemeShadow(),
            Translation = new Vector3(0, 0, 32),
        };
        var (entry, evicted) = Queue.Enqueue(key, seconds * 1000.0);
        if (evicted is { } leaving)
        {
            Queue.Remove(leaving);
            if (CardOf(host, leaving) is { } leavingCard)
            {
                _ = ExitAsync(host, leavingCard);
            }
        }
        var replacedCard = CardOf(host, entry);
        if (replacedCard is not null)
        {
            var index = host.Children.IndexOf(replacedCard);
            host.Children[index] = card;
            card.Translation = new Vector3(0, 0, 32);
        }
        else
        {
            host.Children.Add(card);
        }
        card.Tag = entry;
        StartTicker();
        var v = Motion.VisualOf(card);
        var c = v.Compositor;
        v.StartAnimation("Opacity", Motion.Scalar(c, replacedCard is not null ? 0.6f : 0, 1, Motion.Short4, Curve.StandardDecelerate));
        if (!Motion.Reduced && replacedCard is null)
        {
            v.StartAnimation("Translation", Motion.Vector3(c, new Vector3(36, 0, 32), new Vector3(0, 0, 32), Motion.Medium2, Curve.EmphasizedDecelerate));
        }
        card.PointerEntered += (_, _) => Queue.Pause(entry);
        card.PointerExited += (_, _) => Queue.Resume(entry, seconds * 1000.0);
    }

    private static Border? CardOf(Panel host, ToastEntry entry) =>
        host.Children.OfType<Border>().FirstOrDefault(c => ReferenceEquals(c.Tag, entry));

    private static void StartTicker()
    {
        if (ticker is null)
        {
            ticker = App.MainWindow.DispatcherQueue.CreateTimer();
            ticker.Interval = TimeSpan.FromMilliseconds(TickMs);
            ticker.Tick += (_, _) =>
            {
                var now = Clock.ElapsedMilliseconds;
                var delta = now - lastTickMs;
                lastTickMs = now;
                Queue.Tick(delta);
                StopIdleTicker();
            };
        }
        if (!ticker.IsRunning)
        {
            lastTickMs = Clock.ElapsedMilliseconds;
            ticker.Start();
        }
    }

    private static void StopIdleTicker()
    {
        if (Queue.Entries.Count == 0)
        {
            ticker?.Stop();
        }
    }

    private static async Task ExitAsync(StackPanel host, Border card)
    {
        if (!host.Children.Contains(card))
        {
            return;
        }
        if (card.Tag is ToastEntry dead)
        {
            Queue.Remove(dead);
            StopIdleTicker();
        }
        var v = Motion.VisualOf(card);
        var c = v.Compositor;
        var exit = Motion.Reduced ? Motion.Short2 : Motion.Medium0;
        await Motion.Run(c, _ =>
        {
            v.StartAnimation("Opacity", Motion.Scalar(c, 1, 0, exit, Curve.EmphasizedAccelerate));
            if (!Motion.Reduced)
            {
                v.StartAnimation("Translation", Motion.Vector3(c, new Vector3(0, 0, 32), new Vector3(12, 0, 32), exit, Curve.EmphasizedAccelerate));
            }
        });
        var index = host.Children.IndexOf(card);
        if (index >= 0)
        {
            host.Children.Remove(card);
        }
        if (Motion.Reduced || index < 0 || index >= host.Children.Count)
        {
            return;
        }
        var gap = (float)(card.ActualHeight + host.Spacing);
        for (var i = index; i < host.Children.Count; i++)
        {
            if (host.Children[i] is not Border { } other)
            {
                continue;
            }
            var ov = Motion.VisualOf(other);
            var oc = ov.Compositor;
            ov.Properties.InsertVector3("Translation", new Vector3(0, gap, 32));
            ov.StartAnimation("Translation", Motion.Vector3(oc, new Vector3(0, gap, 32), new Vector3(0, 0, 32), Motion.Short4, Curve.Standard));
        }
    }
}
