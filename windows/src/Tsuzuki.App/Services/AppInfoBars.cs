using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Tsuzuki.App.Design;
using Windows.Foundation;

namespace Tsuzuki.App;

public static class AppInfoBars
{
    private const int MaxShown = 3;

    private sealed record Slot(string Key, InfoBar Bar, Grid Wrap);

    private static readonly Dictionary<string, Slot> bars = [];
    private static readonly HashSet<Grid> closing = [];
    private static bool hooked;
    private static double lockedWidth;

    public static void Show(string key, InfoBarSeverity severity, string title, string message, string? actionLabel = null, Action? action = null)
    {
        var host = App.MainWindow.InfoBars;
        EnsureHostHook(host);
        var fresh = false;
        if (!bars.TryGetValue(key, out var slot))
        {
            var bar = new InfoBar
            {
                IsClosable = true,
                CornerRadius = Design.Tz.Radius("TzCardRadius"),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                VerticalAlignment = VerticalAlignment.Top,
            };
            var wrap = new Grid { Opacity = 0 };
            wrap.Children.Add(bar);
            wrap.SizeChanged += (_, args) =>
            {
                if (wrap.Clip is { } clip)
                {
                    clip.Rect = new Rect(0, 0, args.NewSize.Width, args.NewSize.Height);
                }
            };
            slot = new Slot(key, bar, wrap);
            bar.Closed += (_, _) => Close(slot);
            bars[key] = slot;
            host.Children.Add(wrap);
            while (host.Children.Count > MaxShown && host.Children[0] is Grid oldest && !closing.Contains(oldest))
            {
                var stale = bars.Values.FirstOrDefault(pair => pair.Wrap == oldest);
                if (stale is null)
                {
                    break;
                }
                Close(stale);
            }
            fresh = true;
        }
        else if (slot.Bar.IsOpen && slot.Bar.Severity == severity && slot.Bar.Title == title && slot.Bar.Message == message && (slot.Bar.ActionButton as Button)?.Content as string == actionLabel)
        {
            return;
        }
        var target = slot.Bar;
        target.Severity = severity;
        target.Title = title;
        target.Message = message;
        AutomationProperties.SetName(target, $"{title}. {message}");
        if (actionLabel is not null && action is not null)
        {
            var button = new Button { Content = actionLabel };
            AutomationProperties.SetName(button, actionLabel);
            button.Click += (_, _) => action();
            target.ActionButton = button;
        }
        else
        {
            target.ActionButton = null;
        }
        target.IsOpen = true;
        if (fresh)
        {
            OpenAnimated(slot);
        }
        else if (!closing.Contains(slot.Wrap))
        {
            Relock(slot);
        }
    }

    private static void OpenAnimated(Slot slot)
    {
        var wrap = slot.Wrap;
        wrap.Opacity = 0;
        App.MainWindow.Content.UpdateLayout();
        var natural = wrap.ActualHeight;
        if (Motion.Reduced || natural <= 0)
        {
            wrap.Opacity = 1;
            wrap.Height = natural;
            return;
        }
        wrap.Clip = new RectangleGeometry { Rect = new Rect(0, 0, wrap.ActualWidth, 0) };
        var v = Motion.VisualOf(wrap);
        var c = v.Compositor;
        wrap.Opacity = 1;
        v.StartAnimation("Opacity", Motion.Scalar(c, 0, 1, Motion.Short4, Curve.StandardDecelerate));
        AnimateHeight(wrap, 0, natural, closing: false, done: () =>
        {
            wrap.Height = natural;
            wrap.Clip = null;
        });
    }

    private static void Relock(Slot slot)
    {
        var wrap = slot.Wrap;
        wrap.Height = double.NaN;
        App.MainWindow.Content.UpdateLayout();
        wrap.Height = wrap.ActualHeight;
    }

    private static void EnsureHostHook(Panel host)
    {
        if (hooked)
        {
            return;
        }
        hooked = true;
        host.SizeChanged += (_, args) =>
        {
            if (Math.Abs(args.NewSize.Width - lockedWidth) < 0.5)
            {
                return;
            }
            lockedWidth = args.NewSize.Width;
            foreach (var slot in bars.Values)
            {
                if (!closing.Contains(slot.Wrap) && slot.Bar.IsOpen)
                {
                    Relock(slot);
                }
            }
        };
    }

    public static void SetMessage(string key, string message)
    {
        if (bars.TryGetValue(key, out var slot))
        {
            slot.Bar.Message = message;
        }
    }

    public static void Dismiss(string key)
    {
        if (bars.TryGetValue(key, out var slot))
        {
            Close(slot);
        }
    }

    private static void Close(Slot slot)
    {
        if (!bars.TryGetValue(slot.Key, out var current) || current != slot)
        {
            return;
        }
        bars.Remove(slot.Key);
        var wrap = slot.Wrap;
        if (!wrap.IsLoaded)
        {
            App.MainWindow.InfoBars.Children.Remove(wrap);
            return;
        }
        if (Motion.Reduced || wrap.ActualHeight <= 0)
        {
            App.MainWindow.InfoBars.Children.Remove(wrap);
            return;
        }
        closing.Add(wrap);
        var natural = wrap.ActualHeight;
        wrap.Height = natural;
        wrap.Clip = new RectangleGeometry { Rect = new Rect(0, 0, wrap.ActualWidth, natural) };
        var v = Motion.VisualOf(wrap);
        var c = v.Compositor;
        v.StartAnimation("Opacity", Motion.Scalar(c, (float)wrap.Opacity, 0, Motion.Short4, Curve.StandardAccelerate));
        AnimateHeight(wrap, natural, 0, closing: true, done: () =>
        {
            App.MainWindow.InfoBars.Children.Remove(wrap);
            closing.Remove(wrap);
        });
    }

    private static void AnimateHeight(Grid wrap, double from, double to, bool closing, Action done)
    {
        var story = new Storyboard();
        var anim = new DoubleAnimation
        {
            From = from,
            To = to,
            Duration = new Duration(Motion.Short4),
            EnableDependentAnimation = true,
            EasingFunction = new CubicEase { EasingMode = closing ? EasingMode.EaseIn : EasingMode.EaseOut },
        };
        Storyboard.SetTarget(anim, wrap);
        Storyboard.SetTargetProperty(anim, "Height");
        story.Children.Add(anim);
        story.Completed += (_, _) => done();
        story.Begin();
    }
}
