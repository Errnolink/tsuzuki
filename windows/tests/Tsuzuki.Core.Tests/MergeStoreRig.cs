using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

internal sealed class MergeStoreRig : IDisposable
{
    public MergeStoreRig(bool on = true, Func<long, bool>? readable = null, string? path = null)
    {
        Folder = path is null ? Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N")) : Path.GetDirectoryName(path)!;
        Directory.CreateDirectory(Folder);
        Db = new LibraryDatabase(Path.Combine(Folder, "library.db"), on);
        Db.Initialise();
        if (path is null) Db.SetMetaAsync("local_device_id", "pc-test").GetAwaiter().GetResult();
        Store = new SqliteLibraryStore(Db, readable ?? (id => id != OriginKey.MergedSource));
        Backups = new BackupService(Db, Store);
        Merges = new MergeStore(Db, Store);
    }

    public string Folder { get; }
    public LibraryDatabase Db { get; }
    public SqliteLibraryStore Store { get; }
    public BackupService Backups { get; }
    public MergeStore Merges { get; }

    public void Dispose()
    {
        Db.Dispose();
        SqliteConnection.ClearAllPools();
        if (Directory.Exists(Folder)) Directory.Delete(Folder, true);
    }

    public static async Task<MergeStoreRig> OfCase(string name, bool on = true)
    {
        var rig = new MergeStoreRig(on);
        await rig.Restore(MergeGraphBooks.Packed(name));
        return rig;
    }

    public Task Restore(LegacyMessage backup) => Backups.RestoreAsync(new MemoryStream(backup.Write()));

    public async Task<long> MergeOld(long mangaId, long candidateId)
    {
        using var old = new LibraryDatabase(Db.Path, false);
        return await new SqliteMergeEditor(old, Store).MergeAsync(mangaId, candidateId);
    }

    public async Task<VerifiedBackup> Backup()
    {
        var result = await Backups.CreateAsync(new LocalFolderTarget(Path.Combine(Folder, "backups", Guid.NewGuid().ToString("N"))));
        return await VerifiedBackup.ReadAsync(result.Location);
    }

    public async Task<string> InBackup()
    {
        var bytes = Google.Protobuf.MessageExtensions.ToByteArray(await Backups.RenderLibrary());
        return LegacyMessage.Read(MessageShape.Backup, bytes).ToTree().Canonical();
    }

    public Task<List<string>> Rows() => Db.ReadAsync(db =>
    {
        var rows = new List<string>();
        foreach (var table in db.Query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'merge\\_%' ESCAPE '\\' AND name NOT LIKE 'sqlite%' ORDER BY name").Select(r => r.Text("name")))
        {
            rows.AddRange(db.Query($"SELECT * FROM {table}").Select(row => table + ": " + string.Join(" | ", row.Names.Select(name => name + "=" + (row[name] switch
            {
                byte[] bytes when table == "manga" => LegacyMessage.Read(MessageShape.Manga, bytes).ToTree().Canonical(),
                byte[] bytes => System.Convert.ToHexString(bytes),
                var value => value,
            })))).Order(StringComparer.Ordinal));
        }
        return rows;
    });

    public Task<long> Count(string sql) => Db.ReadAsync(db => db.Scalar<long>(sql));

    public async Task<string> Seen()
    {
        var lines = new List<string>();
        foreach (var entry in (await Store.GetLibraryAsync()).OrderBy(e => e.Title, StringComparer.Ordinal).ThenBy(e => e.ChapterCount))
        {
            lines.Add($"{entry.Title} {entry.ThumbnailUrl} unread {entry.UnreadCount} of {entry.ChapterCount} last {entry.LastReadAt} added {entry.DateAdded} in {string.Join(',', entry.CategoryUids.Order())} {entry.Status}");
            var details = (await Store.GetMangaAsync(entry.MangaId))!;
            lines.Add($"  {details.Author} {details.Artist} {details.Description} {string.Join(',', details.Genres)}");
            lines.AddRange((await Store.GetChaptersAsync(entry.MangaId)).OrderBy(c => c.ChapterId).Select(c => "  " + c));
            lines.AddRange((await Store.GetTrackingAsync(entry.MangaId)).Select(t => $"  tracker {t.SyncId} {t.MediaId} {t.LastChapterRead} {t.Score}"));
        }
        lines.AddRange((await Store.GetHistoryAsync(1000)).Select(h => $"history {h.ChapterId} {h.LastPageRead} {h.LastReadAt}"));
        lines.AddRange((await Store.GetContinueReadingAsync(1000)).Select(c => $"continue {c.Title} {c.ChapterId} {c.LastPageRead}"));
        lines.AddRange((await Store.GetUpdatesAsync(1000)).Select(u => $"update {u.ChapterId} {u.Read}"));
        return string.Join('\n', lines);
    }

    public async Task<IReadOnlyList<long>> ConvertAll()
    {
        var backup = await Backup();
        var ids = new List<long>();
        foreach (var parent in await Merges.CandidatesAsync())
        {
            var result = await Merges.ConvertAsync(parent, backup);
            if (result.Outcome == ConversionOutcome.Done) ids.Add(result.MangaId);
        }
        return ids;
    }

    public async Task<long> Convert()
    {
        var result = await Merges.ConvertAsync(Assert.Single(await Merges.CandidatesAsync()), await Backup());
        Assert.Equal((ConversionOutcome.Done, ""), (result.Outcome, result.Reason));
        return result.MangaId;
    }

    public async Task CheckSound() => Assert.Empty(await Db.ReadAsync(db => db.Query("PRAGMA foreign_key_check")));
}
