using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class MergeStoreTests
{
    public static TheoryData<string> Cases => [.. MergeGraphBooks.Cases];

    private static readonly Dictionary<string, int> Convertible = new()
    {
        ["01-equal-chapter-addresses"] = 1, ["02-no-mangadex"] = 1, ["04-part-no-favourite"] = 2, ["05-bookmarks"] = 1, ["06-same-source-twice"] = 1,
        ["07-missing-source"] = 1, ["08-unknown-fields"] = 1, ["15-result-row-in-manifest"] = 1,
    };

    private static async Task<string> WithoutShelves(MergeStoreRig rig) =>
        System.Text.RegularExpressions.Regex.Replace(await rig.Seen(), "(added \\d+) in [\\d,]*", "$1");

    private static async Task CheckReader(string name, string before, MergeStoreRig rig)
    {
        var after = await WithoutShelves(rig);
        if (name == "04-part-no-favourite") Assert.Subset(after.Split('\n').Where(IsChapter).ToHashSet(), before.Split('\n').Where(IsChapter).ToHashSet());
        else Assert.Equal(before, after);

        static bool IsChapter(string line) => line.StartsWith("  ChapterRow", StringComparison.Ordinal);
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public async Task Every_case_goes_there_and_back_and_there_again(string name)
    {
        using var rig = await MergeStoreRig.OfCase(name);
        var rows = await rig.Rows();
        var seen = await rig.Seen();
        var titles = await WithoutShelves(rig);
        var kept = await rig.InBackup();
        var parents = await rig.Merges.CandidatesAsync();

        var converted = await rig.ConvertAll();

        Assert.Equal(Convertible.GetValueOrDefault(name), converted.Count);
        await CheckReader(name, titles, rig);
        Assert.Equal(kept, await rig.InBackup());
        Assert.Equal(parents.Count - converted.Count, (await rig.Merges.CandidatesAsync()).Count);
        await rig.CheckSound();
        foreach (var id in converted) Assert.NotEqual(OriginKey.MergedSource, (await rig.Store.GetMangaAsync(id))!.Source);

        var backup = await rig.Backup();
        foreach (var id in converted) Assert.Equal(ConversionOutcome.Done, (await rig.Merges.RevertAsync(id, backup)).Outcome);
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(seen, await rig.Seen());
        await rig.CheckSound();

        Assert.Equal(converted.Order(), (await rig.ConvertAll()).Order());
        await CheckReader(name, titles, rig);
        Assert.Equal(kept, await rig.InBackup());
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public async Task What_is_stored_is_what_the_contract_says(string name)
    {
        using var rig = await MergeStoreRig.OfCase(name);
        var expected = MergeConverter.Convert(MergeGraphBooks.Packed(name)).Titles.Where(t => t.Wrapper is not null).ToDictionary(t => t.Owner);
        foreach (var id in await rig.ConvertAll())
        {
            var manga = (await rig.Store.GetMangaAsync(id))!;
            var title = expected[new(manga.Source, manga.Url)];
            Assert.Equal(title.State.Text("title"), manga.Title);
            Assert.Equal(title.State.Flag("favorite"), manga.Favorite);
            var orders = await rig.Db.ReadAsync(db => db.Query("SELECT uid, sort FROM category").ToDictionary(r => r.Long("uid"), r => r.Long("sort")));
            Assert.Equal(title.State.Items<long>("categories"), manga.CategoryUids.Select(uid => orders[uid]).Order());
            Assert.Equal(title.Origins.Select(o => o.Key).ToHashSet(), manga.MergedRefs.Select(r => new OriginKey(r.Source, r.Url)).ToHashSet());
            Assert.Equal(title.InfoOrigin, manga.MergedRefs.Where(r => r.IsInfoManga).Select(r => new OriginKey(r.Source, r.Url)).Single());
            Assert.Equal(title.Trackers.Select(t => t.Decimal("lastChapterRead")), (await rig.Store.GetTrackingAsync(id)).Select(t => t.LastChapterRead));
            Assert.Equal(title.TrackerRecords.Count, await rig.Count($"SELECT COUNT(*) FROM merge_tracker_parked WHERE manga_id = {id}"));
            Assert.Equal(title.Conflicts.Count, await rig.Count($"SELECT COUNT(*) FROM merge_conflict WHERE manga_id = {id}"));
        }
    }

    [Fact]
    public async Task Titles_that_need_the_reader_are_refused_and_say_why()
    {
        async Task<List<string>> Reasons(string name)
        {
            using var rig = await MergeStoreRig.OfCase(name);
            var rows = await rig.Rows();
            var backup = await rig.Backup();
            var reasons = new List<string>();
            foreach (var parent in await rig.Merges.CandidatesAsync()) reasons.Add((await rig.Merges.ConvertAsync(parent, backup)).Reason);
            Assert.Equal(rows, await rig.Rows());
            Assert.Equal(0, await rig.Count("SELECT COUNT(*) FROM merge_journal"));
            return reasons;
        }

        Assert.Equal(["review:weakOwner,severalInfo"], await Reasons("03-competing-info"));
        Assert.All(await Reasons("09-shared-child"), reason => Assert.Equal("quarantine:sharedPart", reason));
        Assert.Equal(["quarantine:noParts", "quarantine:noParts", "retired"], (await Reasons("10-parent-without-parts")).Order());
        Assert.Equal(["review:weakOwner"], await Reasons("11-negative-source-ids"));
        Assert.Equal(["review:trackers"], await Reasons("12-trackers"));
        Assert.Equal(["review:recovery"], await Reasons("13-rows-on-the-parent"));
        Assert.Equal(["review:severalFavorites,weakOwner"], await Reasons("14-several-favourites-and-doubles"));
    }

    [Fact]
    public async Task A_merge_whose_own_title_was_never_stored_is_refused()
    {
        using var rig = await MergeStoreRig.OfCase("07-missing-source");
        var parent = (await rig.Store.FindMangaIdAsync(OriginKey.MergedSource, "/lost/shell"))!.Value;
        Assert.Equal("ownerMissing", (await rig.Merges.ConvertAsync(parent, await rig.Backup())).Reason);
    }

    [Fact]
    public async Task Without_a_backup_that_holds_the_title_as_it_is_nothing_is_written()
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var parent = Assert.Single(await rig.Merges.CandidatesAsync());
        var old = await rig.Backup();
        var chapter = (await rig.Store.GetChaptersAsync(parent)).First(c => !c.Read);
        await rig.Store.SetChapterProgressAsync(chapter.ChapterId, 11, false);
        var rows = await rig.Rows();

        Assert.Equal("backup", (await rig.Merges.ConvertAsync(parent, null)).Reason);
        Assert.Equal("backup", (await rig.Merges.ConvertAsync(parent, old)).Reason);
        Assert.Equal(rows, await rig.Rows());

        var id = await rig.Convert();
        await rig.Store.SetChapterProgressAsync(chapter.ChapterId, 14, false);
        rows = await rig.Rows();
        Assert.Equal("backup", (await rig.Merges.RevertAsync(id, null)).Reason);
        Assert.Equal("backup", (await rig.Merges.RevertAsync(id, old)).Reason);
        Assert.Equal(rows, await rig.Rows());

        var backup = await rig.Backup();
        await rig.Merges.RevertAsync(id, backup);
        Assert.Equal([backup.Name], await rig.Db.ReadAsync(db => db.Query("SELECT backup FROM merge_journal WHERE direction = 'reverted'").Select(r => r.Text("backup")).ToList()));
        Assert.Equal(2, await rig.Count("SELECT COUNT(*) FROM merge_journal WHERE backup <> '' AND backup_digest <> '' AND after <> ''"));
    }

    [Fact]
    public async Task A_damaged_backup_can_not_be_used()
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var made = await rig.Backups.CreateAsync(new Tsuzuki.Core.Backup.LocalFolderTarget(Path.Combine(rig.Folder, "b")));
        var bytes = File.ReadAllBytes(made.Location);
        File.WriteAllBytes(made.Location, bytes[..(bytes.Length / 2)]);
        var error = await Record.ExceptionAsync(() => VerifiedBackup.ReadAsync(made.Location));
        Assert.IsType<InvalidDataException>(error, exactMatch: false);
    }

    public static TheoryData<int, bool> Stops
    {
        get
        {
            var data = new TheoryData<int, bool>();
            foreach (var stage in Enum.GetValues<MergeStage>())
            {
                data.Add((int)stage, false);
                data.Add((int)stage, true);
            }
            return data;
        }
    }

    [Theory]
    [MemberData(nameof(Stops))]
    public async Task A_stop_after_any_stage_leaves_the_rows_from_before(int stage, bool wayBack)
    {
        using var rig = await MergeStoreRig.OfCase("08-unknown-fields");
        var id = wayBack ? await rig.Convert() : Assert.Single(await rig.Merges.CandidatesAsync());
        var rows = await rig.Rows();
        var seen = await rig.Seen();
        var backup = await rig.Backup();
        var copy = Path.Combine(rig.Folder, "crash");
        Directory.CreateDirectory(copy);
        var stopping = new MergeStore(rig.Db, rig.Store)
        {
            AfterStage = reached =>
            {
                if ((int)reached != stage) return;
                foreach (var file in Directory.GetFiles(rig.Folder, "library.db*").Where(f => !f.EndsWith("-shm"))) File.Copy(file, Path.Combine(copy, Path.GetFileName(file)));
                throw new IOException("stopped");
            },
        };

        await Assert.ThrowsAsync<IOException>(() => wayBack ? stopping.RevertAsync(id, backup) : stopping.ConvertAsync(id, backup));

        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(seen, await rig.Seen());
        using (var afterCrash = new MergeStoreRig(path: Path.Combine(copy, "library.db")))
        {
            Assert.Equal(rows, await afterCrash.Rows());
            Assert.Equal(seen, await afterCrash.Seen());
        }
        var result = wayBack ? await rig.Merges.RevertAsync(id, backup) : await rig.Merges.ConvertAsync(id, backup);
        Assert.Equal(ConversionOutcome.Done, result.Outcome);
        Assert.Equal(seen, await rig.Seen());
    }

    [Theory]
    [InlineData("UPDATE chapter SET read = 0, last_page_read = 0 WHERE read = 1")]
    [InlineData("UPDATE manga SET title = 'Other' WHERE id IN (SELECT manga_id FROM merge_title)")]
    [InlineData("UPDATE merge_origin SET priority = priority + 5")]
    [InlineData("DELETE FROM merged_ref; DELETE FROM merge_origin WHERE role = 'attached'")]
    public async Task A_difference_from_the_plan_rolls_everything_back(string fault)
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var parent = Assert.Single(await rig.Merges.CandidatesAsync());
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery($"CREATE TRIGGER fault AFTER INSERT ON merge_outbox BEGIN {fault}; END"));
        var rows = await rig.Rows();
        await Assert.ThrowsAsync<MergeCheckFailedException>(async () => await rig.Merges.ConvertAsync(parent, await rig.Backup()));
        Assert.Equal(rows, await rig.Rows());
    }

    [Fact]
    public async Task What_the_reader_did_in_the_new_form_is_there_after_the_way_back()
    {
        using var rig = await MergeStoreRig.OfCase("08-unknown-fields");
        var before = Assert.Single(await rig.Merges.CandidatesAsync());
        await rig.Store.EditTrackingAsync(before, t => { t.Clear(); t.Add(new Tsuzuki.Core.Proto.BackupTracking { SyncId = 2, MediaId = 77, LastChapterRead = 1 }); return true; });
        var category = await rig.Store.CreateCategoryAsync("New shelf");
        var id = await rig.Convert();
        var chapters = await rig.Store.GetChaptersAsync(id);
        await rig.Store.SetChaptersReadAsync(chapters.Select(c => c.ChapterId).ToList(), true);
        await rig.Store.SetMangaCategoriesAsync(id, [category.Uid]);
        await rig.Store.EditTrackingAsync(id, t => { t[0].LastChapterRead = 9; return true; });
        await rig.Store.SetFavoriteAsync(id, false);
        await rig.Store.SetFavoriteAsync(id, true);
        var seen = await rig.Seen();
        var old = (await rig.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == OriginKey.MergedSource);
        Assert.Equal(9, Assert.Single(old.Tracking).LastChapterRead);
        Assert.True(!old.HasFavorite || old.Favorite);

        var result = await rig.Merges.RevertAsync(id, await rig.Backup());

        Assert.Equal((ConversionOutcome.Done, before), (result.Outcome, result.MangaId));
        Assert.Equal(seen, await rig.Seen());
        Assert.Equal([category.Uid], (await rig.Store.GetMangaAsync(before))!.CategoryUids);
        Assert.Equal(9, Assert.Single(await rig.Store.GetTrackingAsync(before)).LastChapterRead);
        Assert.All(await rig.Store.GetChaptersAsync(before), c => Assert.True(c.Read && c.LastReadAt > 0));
    }

    [Fact]
    public async Task Waiting_tracker_work_and_removed_links_follow_the_title()
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var parent = Assert.Single(await rig.Merges.CandidatesAsync());
        var tracking = new Tsuzuki.Core.Tracking.TrackService(rig.Db, rig.Store, [], TimeProvider.System);
        await tracking.UnlinkedByHandAsync(parent, 1);
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery($"""
            CREATE TABLE IF NOT EXISTS track_queue(manga_id INTEGER NOT NULL, sync_id INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL DEFAULT 0,
                by_hand INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0, account TEXT, PRIMARY KEY(manga_id, sync_id));
            INSERT INTO track_queue(manga_id, sync_id, revision, account) VALUES ({parent}, 2, 5, 'me');
            INSERT INTO track_unlinked VALUES ({parent}, 1);
            INSERT INTO track_removed VALUES ({parent}, 1, 42);
            """));
        var rows = await rig.Rows();
        var id = await rig.Convert();

        Assert.True(await tracking.UnlinkedByHandAsync(id, 1));
        Assert.Equal(1, await rig.Count($"SELECT COUNT(*) FROM track_queue WHERE manga_id = {id} AND sync_id = 2 AND revision = 5"));
        Assert.Contains((1L, (long?)42), (await rig.Db.ReadAsync(db => rig.Store.Items.LoadRemovedLinks(db)))["6969|/title/glass-river"]);

        await rig.Merges.RevertAsync(id, await rig.Backup());
        Assert.Equal(rows, await rig.Rows());
    }

    [Fact]
    public async Task Settings_kept_by_the_old_number_are_moved_once_in_both_directions()
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var parent = Assert.Single(await rig.Merges.CandidatesAsync());
        var id = await rig.Convert();
        Assert.Equal(id, (await rig.Store.GetMangaAsync(parent))!.MangaId);
        Assert.Equal(id, await rig.Store.FindMangaIdAsync(OriginKey.MergedSource, "/title/glass-river"));
        await rig.Merges.RevertAsync(id, await rig.Backup());
        var moves = new List<(long, long)>();
        Task Move(long from, long to) { moves.Add((from, to)); return Task.CompletedTask; }
        Assert.Equal(2, await rig.Merges.DrainAsync(Move));
        Assert.Equal(0, await rig.Merges.DrainAsync(Move));
        Assert.Equal([(parent, id), (id, parent)], moves);
    }

    [Fact]
    public async Task Switched_off_nothing_is_made_read_or_changed()
    {
        Assert.True(MergeStoreSwitch.Enabled);
        foreach (var name in MergeGraphBooks.Cases)
        {
            using var off = await MergeStoreRig.OfCase(name, on: false);
            using var on = await MergeStoreRig.OfCase(name);
            Assert.Equal(0, await off.Count("SELECT COUNT(*) FROM sqlite_master WHERE name LIKE 'merge\\_%' ESCAPE '\\' OR name LIKE 'idx_merge\\_%' ESCAPE '\\'"));
            Assert.Equal(await on.Rows(), await off.Rows());
            Assert.Equal(await on.InBackup(), await off.InBackup());
            var rows = await off.Rows();
            Assert.Empty(await off.Merges.CandidatesAsync());
            var parent = await off.Db.ReadAsync(db => db.Scalar<long>("SELECT id FROM manga WHERE source = 6969 LIMIT 1"));
            Assert.Equal("off", (await off.Merges.ConvertAsync(parent, await off.Backup())).Reason);
            Assert.Equal(0, await off.Merges.DrainAsync((_, _) => throw new InvalidOperationException()));
            Assert.Equal(rows, await off.Rows());
        }
    }

    [Fact]
    public async Task An_older_version_opens_a_converted_library_and_shows_the_whole_title()
    {
        using var rig = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var seen = await rig.Seen();
        var id = await rig.Convert();
        using var old = new MergeStoreRig(on: false, path: rig.Db.Path);
        Assert.Equal(seen, await old.Seen());
        Assert.Equal(id, Assert.Single(await old.Store.GetLibraryAsync(), e => e.IsMerged).MangaId);
        var chapter = (await old.Store.GetChaptersAsync(id)).First(c => !c.Read);
        await old.Store.SetChapterProgressAsync(chapter.ChapterId, 5, true);
        Assert.True((await rig.Store.GetChapterAsync(chapter.ChapterId))!.Read);
        Assert.Contains((await rig.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == chapter.Source && m.Url == "/title/glass-river").Chapters, c => c.Url == chapter.Url && c.Read);
    }

    [Fact]
    public async Task A_library_from_before_opens_unchanged()
    {
        using var old = await MergeStoreRig.OfCase("04-part-no-favourite", on: false);
        var rows = await old.Rows();
        var seen = await old.Seen();
        using var now = new MergeStoreRig(path: old.Db.Path);
        Assert.Equal(rows, await now.Rows());
        Assert.Equal(seen, await now.Seen());
    }
}
