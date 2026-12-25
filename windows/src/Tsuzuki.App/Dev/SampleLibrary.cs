using Microsoft.Data.Sqlite;
using Tsuzuki.Core;
using Tsuzuki.Core.Extensions;

namespace Tsuzuki.App.Dev;

public static class SampleLibrary
{
    internal const int InLibrary = 34;

    public static string Root => Path.Combine(DevBuild.DataRoot!, "sample");

    public static void ApplyDefaults(AppSettings settings)
    {
        if (File.Exists(settings.FilePath))
        {
            return;
        }
        settings.OnboardingDone = true;
        settings.AutoBackup = false;
        settings.CheckForUpdates = false;
        settings.AutoTrackLinks = false;
        settings.BackupDriveChosen = true;
        settings.ReaderHintsShown = true;
        settings.ReaderFilmstrip = true;
        settings.BrowseSource = SampleSource.SourceId;
        Directory.CreateDirectory(Path.GetDirectoryName(settings.FilePath)!);
        settings.Save();
    }

    public static async Task PrepareAsync(Engine engine)
    {
        if (!File.Exists(Path.Combine(Root, "titles.json")))
        {
            return;
        }
        var source = new SampleSource(Root);
        ((IExtensionSourceSink)engine.Sources).Register(source);
        var library = engine.Library;
        if (await library.HasFavouritesAsync())
        {
            return;
        }
        var categories = new Dictionary<string, long>();
        foreach (var name in source.Titles.Select(t => t.Category).Distinct())
        {
            categories[name] = (await library.CreateCategoryAsync(name)).Uid;
        }
        var ids = new List<long>();
        foreach (var title in source.Titles.Take(InLibrary))
        {
            var id = await library.UpsertFromSourceAsync(SampleSource.SourceId, source.Manga(title));
            await library.SetFavoriteAsync(id, true);
            await library.SyncChaptersFromSourceAsync(id, await source.GetChapterListAsync(title.Url));
            await library.SetMangaCategoriesAsync(id, [categories[title.Category]]);
            var chapters = (await library.GetChaptersAsync(id)).OrderBy(c => c.ChapterNumber).ToList();
            var read = ids.Count % 6 == 5 ? 0 : Math.Max(0, chapters.Count - 1 - (ids.Count * 5 % 11));
            await library.SetChaptersReadAsync([.. chapters.Take(read).Select(c => c.ChapterId)], true);
            if (read > 0 && read < chapters.Count && ids.Count % 3 != 2)
            {
                await library.SetChapterProgressAsync(chapters[read].ChapterId, 3 + ids.Count % 5, false);
            }
            ids.Add(id);
        }
        await library.FlushAsync();
        await Task.Run(() => SpreadDates(engine.Paths.Database, ids));
    }

    private static void SpreadDates(string database, List<long> ids)
    {
        using var db = new SqliteConnection($"Data Source={database}");
        db.Open();
        using var transaction = db.BeginTransaction();
        var now = DateTimeOffset.UtcNow;
        for (var i = 0; i < ids.Count; i++)
        {
            using var command = db.CreateCommand();
            command.CommandText = """
                UPDATE manga SET date_added = $added WHERE id = $id;
                UPDATE chapter SET last_read_at = $read WHERE manga_id = $id AND last_read_at > 0;
                UPDATE chapter SET date_fetch = MIN($fetch, date_upload + 3600000) WHERE manga_id = $id;
                """;
            command.Parameters.AddWithValue("$id", ids[i]);
            command.Parameters.AddWithValue("$added", now.AddDays(-3 * i - 1).ToUnixTimeMilliseconds());
            command.Parameters.AddWithValue("$read", now.AddHours(-i * i - 1).ToUnixTimeMilliseconds());
            command.Parameters.AddWithValue("$fetch", now.AddHours(-3 * i).ToUnixTimeMilliseconds());
            command.ExecuteNonQuery();
        }
        transaction.Commit();
    }
}
