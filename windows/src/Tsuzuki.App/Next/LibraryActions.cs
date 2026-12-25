using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Library;
using Tsuzuki.App.Design;

namespace Tsuzuki.App.Next;

internal static class LibraryActions
{
    public static FontFamily Symbols => (FontFamily)Application.Current.Resources["TzIconFont"];

    public static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    public static Style Style(string key) => (Style)Application.Current.Resources[key];

    public static FontIcon Glyph(string glyph, double size = 16) => new() { Glyph = glyph, FontFamily = Symbols, FontSize = size };

    public static (int Read, int Total) Progress(LibraryEntry entry) =>
        (Math.Max(entry.ChapterCount - entry.UnreadCount, 0), entry.ChapterCount);

    public static void ShowFlyout(FrameworkElement target, ContextRequestedEventArgs? e, long mangaId, string title, LibraryEntry? entry, FrameworkElement cover)
    {
        var flyout = new MenuFlyout();
        MenuFlyoutItem Command(string glyph, string label, Func<Task> action, bool enabled = true)
        {
            var item = new MenuFlyoutItem { Text = label, Icon = Glyph(glyph), IsEnabled = enabled };
            item.Click += (_, _) => Ui.Enqueue(target.DispatcherQueue, action, "next-library");
            return item;
        }
        var hasUnread = entry is null || entry.UnreadCount > 0;
        flyout.Items.Add(Command(Icons.Play, entry?.LastReadAt > 0 ? "Continue" : "Read", () => MangaActions.ContinueAsync(mangaId, cover)));
        flyout.Items.Add(Command(Icons.Info, "Open details", () => AppNav.OpenDetailsAsync(mangaId, cover)));
        flyout.Items.Add(new MenuFlyoutSeparator());
        flyout.Items.Add(Command(Icons.Check, "Mark next chapter read", () => MangaActions.MarkNextReadAsync(mangaId), hasUnread));
        flyout.Items.Add(Command(Icons.CheckCheck, "Mark all read", () => MangaActions.MarkAllReadAsync(mangaId), hasUnread));
        if (entry is not null)
        {
            flyout.Items.Add(new MenuFlyoutSeparator());
            flyout.Items.Add(Command(Icons.Tag, "Set categories…", () => MangaActions.ShowCategoriesAsync(mangaId, target)));
            if (MangaActions.MangaDexUrl(entry.Source, entry.Url) is { } url)
            {
                flyout.Items.Add(Command(Icons.Link, "Copy MangaDex link", () =>
                {
                    MangaActions.CopyLink(url);
                    return Task.CompletedTask;
                }));
            }
            flyout.Items.Add(Command(Icons.Trash2, "Remove from library", () => MangaActions.RemoveFromLibraryAsync(mangaId, title)));
        }
        var options = new FlyoutShowOptions();
        if (e is not null && e.TryGetPosition(target, out var point))
        {
            options.Position = point;
        }
        flyout.ShowAt(target, options);
    }
}
