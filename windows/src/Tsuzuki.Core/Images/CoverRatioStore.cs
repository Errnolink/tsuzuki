using System.Collections.Concurrent;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Storage;

namespace Tsuzuki.Core.Images;

public sealed record CoverRatioEntry(string Key, double Ratio);

public sealed class CoverRatioStore
{
    private const int BackfillConcurrency = 4;
    private const int BackfillBatch = 100;

    private const string CreateSql = """
        CREATE TABLE IF NOT EXISTS cover_ratio(
            key TEXT PRIMARY KEY,
            ratio REAL NOT NULL
        )
        """;

    private const string UpsertSql = """
        INSERT INTO cover_ratio(key, ratio) VALUES ($key, $ratio)
        ON CONFLICT(key) DO UPDATE SET ratio = $ratio
        """;

    private readonly string connectionString;
    private readonly ConcurrentDictionary<string, double> snapshot = new();
    private readonly object loadGate = new();
    private readonly object writeGate = new();
    private int loaded;

    public CoverRatioStore(string databasePath)
    {
        connectionString = new SqliteConnectionStringBuilder
        {
            DataSource = databasePath,
            Mode = SqliteOpenMode.ReadWriteCreate,
            Pooling = true,
        }.ToString();
    }

    public event EventHandler<CoverRatioEntry>? RatioLearned;

    public event EventHandler<IReadOnlyList<CoverRatioEntry>>? BatchLearned;

    public int Version { get; private set; }

    public IReadOnlyDictionary<string, double> Snapshot => snapshot;

    public static string CanonicalKey(string url) =>
        Uri.TryCreate(url, UriKind.Absolute, out var uri) ? uri.AbsoluteUri : url;

    public void EnsureLoaded()
    {
        if (Volatile.Read(ref loaded) == 1)
        {
            return;
        }
        lock (loadGate)
        {
            if (Volatile.Read(ref loaded) == 1)
            {
                return;
            }
            using var db = Open();
            db.ExecuteNonQuery(CreateSql);
            db.QueryEach("SELECT key, ratio FROM cover_ratio", row => snapshot[row.GetString(0)] = row.GetDouble(1));
            Volatile.Write(ref loaded, 1);
        }
    }

    public double? Get(string? key) =>
        key is not null && snapshot.TryGetValue(key, out var ratio) ? ratio : null;

    public void Put(string key, double ratio)
    {
        if (!IsUsable(ratio))
        {
            return;
        }
        EnsureLoaded();
        CoverRatioEntry entry;
        lock (writeGate)
        {
            if (snapshot.TryGetValue(key, out var existing) && Math.Abs(existing - ratio) <= 0.0001)
            {
                return;
            }
            try
            {
                using var db = Open();
                db.ExecuteNonQuery(UpsertSql, ("$key", key), ("$ratio", ratio));
            }
            catch (SqliteException)
            {
                return;
            }
            snapshot[key] = ratio;
            Version++;
            entry = new CoverRatioEntry(key, ratio);
        }
        RatioLearned?.Invoke(this, entry);
    }

    public Task BackfillAsync(IReadOnlyList<(string Key, string Path)> items, CancellationToken ct = default)
    {
        EnsureLoaded();
        List<(string Key, string Path)> pending;
        lock (writeGate)
        {
            pending = [];
            foreach (var item in items)
            {
                if (!snapshot.ContainsKey(item.Key))
                {
                    pending.Add(item);
                }
            }
        }
        if (pending.Count == 0)
        {
            return Task.CompletedTask;
        }
        return Task.Run(() => RunBackfill(pending, ct), ct);
    }

    private void RunBackfill(List<(string Key, string Path)> pending, CancellationToken ct)
    {
        for (var offset = 0; offset < pending.Count; offset += BackfillBatch)
        {
            if (ct.IsCancellationRequested)
            {
                return;
            }
            var size = Math.Min(BackfillBatch, pending.Count - offset);
            var results = new CoverRatioEntry?[size];
            var cursor = -1;
            var threads = new Thread[BackfillConcurrency];
            for (var t = 0; t < threads.Length; t++)
            {
                threads[t] = new Thread(() =>
                {
                    while (true)
                    {
                        var i = Interlocked.Increment(ref cursor);
                        if (i >= size || ct.IsCancellationRequested)
                        {
                            return;
                        }
                        var (key, path) = pending[offset + i];
                        if (ImageHeader.Read(path) is (int width, int height) && IsUsable((double)height / width))
                        {
                            results[i] = new CoverRatioEntry(key, (double)height / width);
                        }
                    }
                })
                {
                    IsBackground = true,
                    Priority = ThreadPriority.BelowNormal,
                };
                threads[t].Start();
            }
            foreach (var thread in threads)
            {
                thread.Join();
            }
            var batch = new List<CoverRatioEntry>(size);
            for (var i = 0; i < size; i++)
            {
                if (results[i] is { } entry)
                {
                    batch.Add(entry);
                }
            }
            if (batch.Count == 0)
            {
                continue;
            }
            lock (writeGate)
            {
                try
                {
                    using var db = Open();
                    using var tx = db.BeginTransaction();
                    foreach (var entry in batch)
                    {
                        db.ExecuteNonQuery(UpsertSql, ("$key", entry.Key), ("$ratio", entry.Ratio));
                    }
                    tx.Commit();
                }
                catch (SqliteException)
                {
                    return;
                }
                foreach (var entry in batch)
                {
                    snapshot[entry.Key] = entry.Ratio;
                }
                Version++;
            }
            BatchLearned?.Invoke(this, batch);
        }
    }

    private static bool IsUsable(double ratio) => double.IsFinite(ratio) && ratio > 0;

    private SqliteConnection Open()
    {
        var db = new SqliteConnection(connectionString);
        db.Open();
        return db;
    }
}
