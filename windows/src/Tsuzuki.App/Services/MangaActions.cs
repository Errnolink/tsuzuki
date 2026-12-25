using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Library;
using Windows.ApplicationModel.DataTransfer;

namespace Tsuzuki.App;

public static class MangaActions
{
    private const long MangaDexSource = 2499283573021220255;

    public static Uri? MangaDexUrl(long source, string url) =>
        source == MangaDexSource && url.StartsWith("/manga/", StringComparison.Ordinal)
            ? new Uri("https://mangadex.org/title/" + url["/manga/".Length..])
            : null;

    public static async Task ContinueAsync(long mangaId, FrameworkElement? from)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var groups = ChapterGrouping.Group(await engine.Library.GetChaptersAsync(mangaId), mangaId);
        if (ChapterGrouping.NextToRead(groups) is { } next)
        {
            await OpenGroupAsync(mangaId, next, from);
        }
        else
        {
            Toasts.Show("No chapters yet", "Open the details to check the source for chapters.", Icons.Info);
        }
    }

    public static async Task OpenGroupAsync(long mangaId, ChapterGroup group, FrameworkElement? from)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        if (group.Start(CanOpen) is not { } start)
        {
            var missing = group.Resume ?? group.Primary;
            if (missing.ExternalUrl is { } external && Uri.TryCreate(external, UriKind.Absolute, out var uri))
            {
                await Windows.System.Launcher.LaunchUriAsync(uri);
                return;
            }
            if (!await MissingSource.OfferAsync(missing.Source))
            {
                return;
            }
            await AppNav.OpenReaderAsync(mangaId, missing.ChapterId, missing.Read ? 0 : Math.Max(missing.LastPageRead, 0), from);
            return;
        }
        await AppNav.OpenReaderAsync(mangaId, start.Copy.ChapterId, start.Page, from);
        if (start.LeftBehind is { } left)
        {
            var version = left.Scanlator ?? engine.Sources.DisplayName(left.Source);
            Toasts.Show("This is another version of the chapter", $"You were on page {left.LastPageRead + 1} of {version}, which can't be opened here.", Icons.Info,
                actionLabel: MissingSource.CanOffer(left.Source) ? "Get extension" : null,
                action: lead => _ = Log.Guard("left-behind-source", async () =>
                {
                    if (await MissingSource.OfferAsync(left.Source))
                    {
                        await AppNav.OpenReaderAsync(mangaId, left.ChapterId, left.LastPageRead, null);
                    }
                }), seconds: 8);
        }

        bool CanOpen(ChapterRow copy) =>
            (copy.Readable && copy.ExternalUrl is null) || engine.Downloads.IsDownloaded(copy.OwnerMangaId, copy.Url);
    }

    public static async Task OpenChapterAsync(long mangaId, long chapterId, FrameworkElement? from)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var groups = ChapterGrouping.Group(await engine.Library.GetChaptersAsync(mangaId), mangaId);
        if (groups.FirstOrDefault(g => g.Copies.Any(c => c.ChapterId == chapterId)) is { } group)
        {
            await OpenGroupAsync(mangaId, group, from);
        }
    }

    public static async Task MarkNextReadAsync(long mangaId)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var groups = ChapterGrouping.Group(await engine.Library.GetChaptersAsync(mangaId), mangaId);
        if (ChapterGrouping.NextToRead(groups) is not { } next || (next.Read && !next.InProgress))
        {
            Toasts.Show("You're caught up", null, Icons.CircleCheck, seconds: 3);
            return;
        }
        await engine.Library.SetChaptersReadAsync(new[] { next.Primary }.Concat(next.Alternates).Select(c => c.ChapterId).ToList(), true);
        var number = next.Number >= 0 ? "Ch. " + Format.ChapterNumber(next.Number) : next.Primary.Name;
        Toasts.Show($"Marked {number} as read", null, Icons.Check, seconds: 3);
    }

    public static async Task MarkAllReadAsync(long mangaId)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var chapters = await engine.Library.GetChaptersAsync(mangaId);
        var unread = chapters.Where(c => !c.Read).Select(c => c.ChapterId).ToList();
        if (unread.Count > 0)
        {
            await engine.Library.SetChaptersReadAsync(unread, true);
        }
        Toasts.Show("Marked all as read", null, Icons.CheckCheck, seconds: 3);
    }

    public static async Task RemoveFromLibraryAsync(long mangaId, string title)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        if (!await Dialogs.ConfirmDestructiveAsync($"Remove {title} from library?", "Your reading progress is kept." + (AppHost.PhonePaired ? " Your phone drops it from its library at the next sync." : string.Empty), "Remove", "Keep"))
        {
            return;
        }
        await engine.Library.SetFavoriteAsync(mangaId, false);
        Toasts.Show("Removed from your library", null, Icons.Close);
    }

    public static void CopyLink(Uri url)
    {
        var package = new DataPackage();
        package.SetText(url.ToString());
        Clipboard.SetContent(package);
        Toasts.Show("Copied", "MangaDex link", Icons.Copy, seconds: 2);
    }

    public static async Task ShowCategoriesAsync(long mangaId, FrameworkElement anchor)
    {
        if (Services.Engine is not { } engine || await engine.Library.GetMangaAsync(mangaId) is not { } manga)
        {
            return;
        }
        var categories = await engine.Library.GetCategoriesAsync();
        var menu = new MenuFlyout { Placement = FlyoutPlacementMode.Bottom };
        var selected = manga.CategoryUids.ToHashSet();
        foreach (var category in categories.OrderBy(c => c.Order))
        {
            var item = new ToggleMenuFlyoutItem { Text = category.Name, IsChecked = selected.Contains(category.Uid) };
            item.Click += (_, _) =>
            {
                if (item.IsChecked)
                {
                    selected.Add(category.Uid);
                }
                else
                {
                    selected.Remove(category.Uid);
                }
                _ = Log.Guard("category-set", () => engine.Library.SetMangaCategoriesAsync(mangaId, selected.ToList()));
            };
            menu.Items.Add(item);
        }
        if (categories.Count > 0)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
        }
        var create = new MenuFlyoutItem { Text = "New category…", Icon = new FontIcon { Glyph = Icons.Plus, FontFamily = (FontFamily)Application.Current.Resources["TzIconFont"] } };
        create.Click += (_, _) => _ = Log.Guard("category-create", async () =>
        {
            var name = await Dialogs.PromptAsync("New category", "Name", "Create");
            if (!string.IsNullOrWhiteSpace(name))
            {
                var category = await engine.Library.CreateCategoryAsync(name.Trim());
                selected.Add(category.Uid);
                await engine.Library.SetMangaCategoriesAsync(mangaId, selected.ToList());
            }
        });
        menu.Items.Add(create);
        menu.ShowAt(anchor);
    }
}
