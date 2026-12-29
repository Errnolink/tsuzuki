using Google.Protobuf;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Library;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class BackupRestoreTests
{
    private const long MdSource = 2499283573021220255;

    [Fact]
    public async Task Restoring_newer_history_keeps_the_pc_library_and_category_membership()
    {
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var local = TestLib.Manga(MdSource, "/manga/a", version: 1).WithCategories(0);
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(local).WithCategories(TestLib.Category("Reading", 42, 0)).ToByteArray()));
        var history = TestLib.Manga(MdSource, local.Url, "Updated", version: 2);
        history.Favorite = false;
        history.Chapters.Add(TestLib.Chapter("/chapter/1", page: 8));
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(history).ToByteArray()));

        Assert.Single(await store.GetLibraryAsync());
        var saved = Assert.Single((await service.RenderLibrary()).BackupManga);
        Assert.Equal("Updated", saved.Title);
        Assert.Equal([0L], saved.Categories);
        Assert.Equal(8, Assert.Single(saved.Chapters).LastPageRead);
    }

    [Fact]
    public async Task Restoring_an_older_favourite_adds_to_newer_local_history_without_losing_progress()
    {
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var history = TestLib.Manga(MdSource, "/manga/b", "Local", 8, 100, TestLib.Chapter("/1", page: 11, version: 5));
        history.Favorite = false;
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(history).ToByteArray()));
        var favourite = TestLib.Manga(MdSource, history.Url, "Old", 2, 10, TestLib.Chapter("/1", page: 2, version: 1)).WithCategories(0);
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(favourite).WithCategories(TestLib.Category("Reading", 3, 0)).ToByteArray()));
        var id = Assert.Single(await store.GetLibraryAsync()).MangaId;
        Assert.Equal(11, Assert.Single(await store.GetChaptersAsync(id)).LastPageRead);
        Assert.Equal([3L], (await store.GetMangaAsync(id))!.CategoryUids);
    }

    [Fact]
    public async Task RestoreRaisesLibraryChangedWithTouchedManga()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            ChangeOrigin? origin = null;
            var raised = 0;
            store.Changed += (_, e) =>
            {
                origin = e.Origin;
                raised = e.MangaIds.Count;
            };
            var service = new BackupService(db, store);
            await using var stream = new MemoryStream(TestLib.Backup(
                TestLib.Manga(MdSource, "/manga/restored", "Restored", version: 3, modified: 5000,
                    TestLib.Chapter("/chapter/1", number: 1))).ToByteArray());
            var result = await service.RestoreAsync(stream);

            Assert.Equal(1, result.MangaAdded);
            Assert.Equal(ChangeOrigin.Local, origin);
            Assert.True(raised > 0);
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task Neko_MangaDex_links_share_progress_with_the_canonical_title_but_other_sources_keep_the_slash()
    {
        const string url = "/manga/48b64d05-2337-4a16-b6e8-c5ef0dce2526";
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var backup = TestLib.Backup(TestLib.Manga(MdSource, url + "/", "Neko", 1, 1, TestLib.Chapter("/ch", page: 9)),
            TestLib.Manga(42, url + "/", "Other"));
        await service.RestoreAsync(new MemoryStream(backup.ToByteArray()));
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(TestLib.Manga(MdSource, url, version: 2)).ToByteArray()));

        var titles = (await service.RenderLibrary()).BackupManga;
        var manga = Assert.Single(titles, m => m.Source == MdSource);
        Assert.Equal(url, manga.Url);
        Assert.Equal(9, Assert.Single(manga.Chapters).LastPageRead);
        Assert.Equal(url + "/", Assert.Single(titles, m => m.Source == 42).Url);
    }

    [Fact]
    public async Task Existing_MangaDex_links_keep_their_database_id_and_progress_on_upgrade()
    {
        const string url = "/manga/48b64d05-2337-4a16-b6e8-c5ef0dce2526";
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var id = await store.UpsertFromSourceAsync(MdSource, new Tsuzuki.Core.Sources.SManga(url + "/", "Old"));
        await store.SyncChaptersFromSourceAsync(id, [new Tsuzuki.Core.Sources.SChapter("/chapter/1", "First")]);
        var chapter = Assert.Single(await store.GetChaptersAsync(id));
        await store.SetChapterProgressAsync(chapter.ChapterId, 5, false);
        using (var connection = db.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "DELETE FROM meta WHERE key = 'mangadex_url_repair'";
            command.ExecuteNonQuery();
        }
        db.Initialise();
        var after = await store.UpsertFromSourceAsync(MdSource, new Tsuzuki.Core.Sources.SManga(url, "Current"));

        Assert.Equal(id, after);
        Assert.Equal(5, Assert.Single(await store.GetChaptersAsync(after)).LastPageRead);
    }

    [Fact]
    public async Task TargetDiscoveryProbesOnceWhileFreshWithoutBlockingTheCaller()
    {
        var (db, _) = TestLib.NewLibrary();
        try
        {
            var probes = 0;
            using var gate = new ManualResetEventSlim();
            var service = new BackupService(db, () =>
            {
                gate.Wait();
                Interlocked.Increment(ref probes);
                return [new LocalFolderTarget(Path.GetTempPath())];
            });

            var pending = service.DiscoverTargetsAsync();
            Assert.False(pending.IsCompleted);
            gate.Set();
            var first = await pending;
            var second = await service.DiscoverTargetsAsync();

            Assert.Equal(1, probes);
            Assert.Same(first, second);
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task Restoring_both_MangaDex_addresses_keeps_the_library_copy_and_its_categories()
    {
        const string url = "/manga/48b64d05-2337-4a16-b6e8-c5ef0dce2526";
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var slashed = TestLib.Manga(MdSource, url + "/", "Neko", 1, 1, TestLib.Chapter("/ch", page: 3)).WithCategories(0);
        slashed.Favorite = true;
        var plain = TestLib.Manga(MdSource, url, "Plain", 3, 10, TestLib.Chapter("/ch", page: 9));
        plain.Favorite = false;
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(slashed, plain).WithCategories(TestLib.Category("Reading", 3, 0)).ToByteArray()));

        var entry = Assert.Single(await store.GetLibraryAsync());
        Assert.Equal(url + "/", entry.Url);
        Assert.Equal([3L], entry.CategoryUids);
        var titles = (await service.RenderLibrary()).BackupManga;
        Assert.Equal(9, Assert.Single(Assert.Single(titles, m => m.Url == url).Chapters).LastPageRead);
        Assert.Equal(3, Assert.Single(Assert.Single(titles, m => m.Url == url + "/").Chapters).LastPageRead);
    }

    [Fact]
    public async Task A_slash_address_stored_on_the_pc_is_not_merged_into_a_plain_one_by_a_later_sync()
    {
        const string url = "/manga/48b64d05-2337-4a16-b6e8-c5ef0dce2526";
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var old = await store.UpsertFromSourceAsync(MdSource, new Tsuzuki.Core.Sources.SManga(url + "/", "Neko"));
        await store.SetFavoriteAsync(old, true);
        var plain = await store.UpsertFromSourceAsync(MdSource, new Tsuzuki.Core.Sources.SManga(url, "Plain"));
        await store.SetFavoriteAsync(plain, true);
        var slashed = TestLib.Manga(MdSource, url + "/", "Neko", 5, 50, TestLib.Chapter("/ch", page: 8));
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(slashed).ToByteArray()));

        Assert.Equal(8, Assert.Single(await store.GetChaptersAsync(old)).LastPageRead);
        Assert.Empty(await store.GetChaptersAsync(plain));
    }

    [Fact]
    public async Task Backup_round_trip_keeps_history_outside_the_library()
    {
        var (db, store) = TestLib.NewLibrary();
        using var owned = db;
        var service = new BackupService(db, store);
        var history = TestLib.Manga(MdSource, "/manga/a", version: 2);
        history.Favorite = false;
        history.Chapters.Add(TestLib.Chapter("/chapter/1", page: 8));
        await service.RestoreAsync(new MemoryStream(TestLib.Backup(history).ToByteArray()));
        var result = await service.CreateAsync(new LocalFolderTarget(Path.GetDirectoryName(db.Path)!));
        var (other, restored) = TestLib.NewLibrary();
        using var otherOwned = other;
        var restore = new BackupService(other, restored);
        using var stream = File.OpenRead(result.Location);
        Assert.Equal(1, (await restore.RestoreAsync(stream)).MangaAdded);
        Assert.Empty(await restored.GetLibraryAsync());
        Assert.Equal(8, Assert.Single(Assert.Single((await restore.RenderLibrary()).BackupManga).Chapters).LastPageRead);
    }

    [Fact]
    public async Task TwoBackupsInTheSameSecondProduceTwoFiles()
    {
        var (db, store) = TestLib.NewLibrary();
        var folder = Path.Combine(Path.GetTempPath(), "tsuzuki-test-" + Guid.NewGuid().ToString("N"));
        try
        {
            await using var seed = new MemoryStream(TestLib.Backup(
                TestLib.Manga(MdSource, "/manga/one", "One", version: 3, modified: 5000,
                    TestLib.Chapter("/chapter/1", number: 1))).ToByteArray());
            var service = new BackupService(db, store);
            await service.RestoreAsync(seed);
            var target = new LocalFolderTarget(folder);
            var first = await service.CreateAsync(target);
            var second = await service.CreateAsync(target);

            Assert.NotEqual(first.Location, second.Location);
            var files = Directory.GetFiles(folder, BackupFiles.Prefix + "*" + BackupFiles.Extension);
            Assert.Equal(2, files.Length);
            Assert.All(files, f => Assert.True(new FileInfo(f).Length > 0));
        }
        finally
        {
            db.Dispose();
            try { Directory.Delete(folder, true); } catch (IOException) { }
        }
    }

    [Fact]
    public async Task PruneKeepsTheNewestOwnBackupsAndNeverTouchesOtherFiles()
    {
        var folder = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var ct = TestContext.Current.CancellationToken;
            for (var i = 0; i < 4; i++)
            {
                var file = Path.Combine(folder, $"tsuzuki-pc_2026-01-0{i + 1}_10-00.tachibk");
                await File.WriteAllTextAsync(file, "x", ct);
                File.SetLastWriteTime(file, new DateTime(2026, 1, 1).AddDays(i));
            }
            var mihon = Path.Combine(folder, "eu.kanade.tachiyomi_2025-12-01.tachibk");
            await File.WriteAllTextAsync(mihon, "x", ct);
            File.SetLastWriteTime(mihon, new DateTime(2025, 12, 1));
            var target = new LocalFolderTarget(folder);

            await target.PruneAsync(1, ct);

            var kept = (await target.ListAsync(ct)).Select(f => f.Name).Order().ToList();
            Assert.Equal(["eu.kanade.tachiyomi_2025-12-01.tachibk", "tsuzuki-pc_2026-01-04_10-00.tachibk"], kept);
        }
        finally
        {
            Directory.Delete(folder, recursive: true);
        }
    }
}
