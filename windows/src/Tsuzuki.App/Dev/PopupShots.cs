using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Navigation;
using Windows.Foundation;

namespace Tsuzuki.App.Dev;

public static partial class RenderRun
{
    private static async Task PopupsAsync(MainWindow window, IntPtr hwnd, string output, string theme)
    {
        Resize(window, hwnd, 1280, 720);
        await Task.Delay(500);

        Func<FrameworkElement, Point>? anchor = null;

        async Task Shoot(string name, Func<Task<Action>> open)
        {
            anchor = null;
            try
            {
                var close = await open();
                await Task.Delay(1200);
                // Opened by code, the first entry wears a keyboard focus ring that a click does not give it.
                var focused = FocusManager.GetFocusedElement(window.ContentRoot.XamlRoot) as Control;
                focused?.Focus(FocusState.Pointer);
                await Task.Delay(200);
                var (width, height, pixels) = Grab(hwnd);
                await LayPopupsOverAsync(window, width, height, pixels, anchor);
                await SaveAsync(Path.Combine(output, $"popup-{name}-{theme}.png"), width, height, pixels);
                Note("POPUP " + name, hwnd);
                close();
            }
            catch (Exception e)
            {
                Note($"FAIL popup={name} {e.GetType().Name}: {e.Message}", hwnd);
            }
            await Task.Delay(500);
        }

        Point Corner(FrameworkElement of, double x, double y) => of.TransformToVisual(window.ContentRoot).TransformPoint(new Point(x, y));

        Button Named(string name) => Descendants<Button>(window.ContentRoot).First(b => b.ActualWidth > 0 && AutomationProperties.GetName(b) == name);

        async Task<Action> Flyout(string button)
        {
            var target = Named(button);
            await Task.Yield();
            target.Flyout.ShowAt(target);
            return target.Flyout.Hide;
        }

        await Shoot("dropdown", async () =>
        {
            await window.NavigateRootAsync("settings");
            await SettleAsync(window);
            ((Pages.SettingsPage)window.Nav.Top!).ScrollOffset = 0;
            await Task.Delay(300);
            var box = Descendants<ComboBox>(window.Nav.Top!).ElementAt(2);
            box.IsDropDownOpen = true;
            // Windows lays the chosen entry over the box itself.
            anchor = list =>
            {
                var chosen = (FrameworkElement)box.ContainerFromIndex(box.SelectedIndex);
                var inside = chosen.TransformToVisual(list).TransformPoint(new Point(0, chosen.ActualHeight / 2));
                var middle = Corner(box, 0, box.ActualHeight / 2);
                return new Point(middle.X, middle.Y - inside.Y);
            };
            return () => box.IsDropDownOpen = false;
        });
        await Shoot("cover-menu", async () =>
        {
            await window.NavigateRootAsync("library");
            await SettleAsync(window);
            var tile = Descendants<Next.CoverTile>(window.Nav.Top!).Where(t => t.ActualWidth > 0).OrderBy(t => Corner(t, 0, 0).Y).ThenBy(t => Corner(t, 0, 0).X).ElementAt(2);
            var entry = (await Services.Engine!.Library.GetLibraryAsync()).First(e => e.MangaId == tile.Data!.MangaId);
            anchor = _ => Corner(tile, tile.ActualWidth / 2, tile.ActualHeight / 3);
            Next.LibraryActions.ShowFlyout(tile, null, entry.MangaId, entry.Title, entry, tile);
            return () => ClosePopups(window);
        });
        await window.NavigateRootAsync("library");
        await AppNav.OpenDetailsAsync(await FirstTitleAsync(), null);
        await SettleAsync(window);
        await Shoot("tracking", () => Flyout("Tracking"));
        await window.GoBackAsync();
        await window.NavigateRootAsync("browse");
        await SettleAsync(window);
        await Shoot("sources", async () =>
        {
            await Task.Yield();
            var picker = Descendants<DropDownButton>(window.Nav.Top!).First();
            anchor = _ => Corner(picker, 0, picker.ActualHeight + Design.Tz.Space.XSmall);
            picker.Flyout.ShowAt(picker);
            return picker.Flyout.Hide;
        });
        await Shoot("filters", async () =>
        {
            var filters = Named("Filters");
            ((Microsoft.UI.Xaml.Automation.Provider.IInvokeProvider)new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(filters)).Invoke();
            await Task.Delay(1500);
            return () => ClosePopups(window);
        });
        await Shoot("plus", async () =>
        {
            await Task.Yield();
            var tile = Descendants<MangaTile>(window.Nav.Top!).First(t => t is { ActualWidth: > 0, Data: { AddAction: not null, InLibrary: false } });
            tile.ShowAddPointer(true);
            return () => tile.ShowAddPointer(false);
        });
    }

    private static void ClosePopups(MainWindow window)
    {
        foreach (var popup in VisualTreeHelper.GetOpenPopupsForXamlRoot(window.ContentRoot.XamlRoot))
        {
            popup.IsOpen = false;
        }
    }

    /// <summary>Menus open in windows of their own, which a picture of the main window leaves out.</summary>
    private static async Task LayPopupsOverAsync(MainWindow window, int width, int height, byte[] pixels, Func<FrameworkElement, Point>? anchor)
    {
        var scale = window.ContentRoot.XamlRoot.RasterizationScale;
        foreach (var popup in VisualTreeHelper.GetOpenPopupsForXamlRoot(window.ContentRoot.XamlRoot).Reverse())
        {
            if (popup.Child is not FrameworkElement { ActualWidth: > 0 } child || popup.Child is ToolTip)
            {
                continue;
            }
            child = Descendants<Border>(child).FirstOrDefault(b => b.Name == "PopupBorder") ?? child;
            var picture = new RenderTargetBitmap();
            await picture.RenderAsync(child);
            var top = (await picture.GetPixelsAsync()).ToArray();
            var at = anchor?.Invoke(child) ?? child.TransformToVisual(window.ContentRoot).TransformPoint(default);
            // The window stands off screen here, and Windows moves its menus onto the screen.
            var left = Math.Clamp((int)Math.Round(at.X * scale), 0, Math.Max(0, width - picture.PixelWidth));
            var down = Math.Clamp((int)Math.Round(at.Y * scale), 0, Math.Max(0, height - picture.PixelHeight));
            Note($"LAID {popup.Child.GetType().Name} at={at.X:F0},{at.Y:F0} size={picture.PixelWidth}x{picture.PixelHeight}", Handle(window));
            for (var y = Math.Max(0, -down); y < picture.PixelHeight && y + down < height; y++)
            {
                for (var x = Math.Max(0, -left); x < picture.PixelWidth && x + left < width; x++)
                {
                    var from = (y * picture.PixelWidth + x) * 4;
                    var to = ((y + down) * width + x + left) * 4;
                    var rest = 255 - top[from + 3];
                    for (var c = 0; c < 3; c++)
                    {
                        pixels[to + c] = (byte)Math.Min(255, top[from + c] + pixels[to + c] * rest / 255);
                    }
                }
            }
        }
    }
}
