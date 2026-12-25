using Google.Protobuf;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

public class RestoreKeepsTests
{
    private const long Source = 2499283573021220255;
    private const string Url = "/manga/1";

    [Fact]
    public async Task SettingsOfASourceComeBackUnderTheirOwnSource()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var backup = TestLib.Backup();
            foreach (var key in new[] { "source_1", "source_2" })
            {
                var group = new BackupSourcePreferences { SourceKey = key };
                group.Prefs.Add(new BackupPreference { Key = "quality" });
                backup.BackupSourcePreferences.Add(group);
            }
            await RestoreAsync(new BackupService(db, store), backup);

            using var connection = db.Open();
            var rendered = new ItemStore(db).RenderStore(connection).BackupSourcePreferences;
            Assert.Equal(["source_1", "source_2"], rendered.Select(g => g.SourceKey).Order());
            Assert.All(rendered, g => Assert.Equal("quality", Assert.Single(g.Prefs).Key));
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task ABackupWithMoreEditsButLessReadDoesNotTakeThePlaceBack()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var service = new BackupService(db, store);
            await RestoreAsync(service, WithChapter(edits: 2, read: true, page: 17, bookmark: true));
            await RestoreAsync(service, WithChapter(edits: 9, read: false, page: 3, bookmark: false));

            var chapter = Assert.Single(Rendered(db).Chapters);
            Assert.True(chapter.Read);
            Assert.True(chapter.Bookmark);
            Assert.Equal(17, chapter.LastPageRead);
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task ABackupThatIsFurtherAheadMovesThePlaceOn()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var service = new BackupService(db, store);
            await RestoreAsync(service, WithChapter(edits: 9, read: false, page: 3, bookmark: false));
            await RestoreAsync(service, WithChapter(edits: 2, read: true, page: 17, bookmark: false));

            Assert.True(Assert.Single(Rendered(db).Chapters).Read);
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task ATitleThatHoldsOneTrackerTwiceCanBeRestoredAgain()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var service = new BackupService(db, store);
            await RestoreAsync(service, WithTrackers(edits: 1, 4, 12));
            await RestoreAsync(service, WithTrackers(edits: 2, 5));

            Assert.Equal(12, Rendered(db).Tracking.Max(t => t.LastChapterRead));
        }
        finally
        {
            db.Dispose();
        }
    }

    private static BackupMessage WithChapter(int edits, bool read, int page, bool bookmark)
    {
        var chapter = TestLib.Chapter("/chapter/1", number: 1);
        (chapter.Version, chapter.LastModifiedAt) = (edits, 1000 + edits);
        (chapter.Read, chapter.LastPageRead, chapter.Bookmark) = (read, page, bookmark);
        return TestLib.Backup(TestLib.Manga(Source, Url, "Manga", 1, 1000, chapter));
    }

    private static BackupMessage WithTrackers(int edits, params float[] chapters)
    {
        var manga = TestLib.Manga(Source, Url, version: edits, modified: 1000 + edits);
        foreach (var read in chapters) manga.Tracking.Add(new BackupTracking { SyncId = 2, MediaId = 7, LastChapterRead = read });
        return TestLib.Backup(manga);
    }

    private static BackupManga Rendered(LibraryDatabase db)
    {
        using var connection = db.Open();
        return TestLib.FindManga(new ItemStore(db).RenderStore(connection), Source, Url);
    }

    private static async Task RestoreAsync(BackupService service, BackupMessage backup)
    {
        await using var stream = new MemoryStream(backup.ToByteArray());
        await service.RestoreAsync(stream);
    }
}
