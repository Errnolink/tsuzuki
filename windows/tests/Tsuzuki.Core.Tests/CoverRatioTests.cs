using Tsuzuki.Core.Images;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class CoverRatioTests
{
    private static string NewDir()
    {
        var dir = Path.Combine(TestLib.TempRoot, "cover-ratio-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        return dir;
    }

    private static byte[] Png(int width, int height)
    {
        var data = new List<byte>
        {
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13,
            (byte)'I', (byte)'H', (byte)'D', (byte)'R',
            (byte)(width >> 24), (byte)(width >> 16), (byte)(width >> 8), (byte)width,
            (byte)(height >> 24), (byte)(height >> 16), (byte)(height >> 8), (byte)height,
            8, 6, 0, 0, 0,
        };
        return [.. data];
    }

    private static byte[] Jpeg(int width, int height)
    {
        var data = new List<byte> { 0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, (byte)'J', (byte)'F', (byte)'I', (byte)'F', 0 };
        for (var i = 0; i < 9; i++)
        {
            data.Add(0);
        }
        data.AddRange([0xFF, 0xC0, 0x00, 0x11, 8, (byte)(height >> 8), (byte)height, (byte)(width >> 8), (byte)width, 3]);
        for (var i = 0; i < 11; i++)
        {
            data.Add(0);
        }
        return [.. data];
    }

    private static byte[] WebpVp8(int width, int height)
    {
        var body = new List<byte>
        {
            (byte)'V', (byte)'P', (byte)'8', (byte)' ',
            10, 0, 0, 0,
            0, 0, 0,
            0x9D, 0x01, 0x2A,
            (byte)(width & 0xFF), (byte)((width >> 8) & 0xFF),
            (byte)(height & 0xFF), (byte)((height >> 8) & 0xFF),
        };
        var riffSize = 4 + body.Count;
        var data = new List<byte>
        {
            (byte)'R', (byte)'I', (byte)'F', (byte)'F',
            (byte)(riffSize & 0xFF), (byte)((riffSize >> 8) & 0xFF), (byte)((riffSize >> 16) & 0xFF), 0,
            (byte)'W', (byte)'E', (byte)'B', (byte)'P',
        };
        data.AddRange(body);
        return [.. data];
    }

    [Fact]
    public void A_600x1800_header_gives_3_0_before_clamping()
    {
        var dims = ImageHeader.Parse(Png(600, 1800));

        Assert.Equal((600, 1800), dims);
        Assert.Equal(3.0, (double)dims!.Value.Height / dims.Value.Width);
    }

    [Fact]
    public void Jpeg_and_webp_headers_report_dimensions()
    {
        Assert.Equal((1000, 1600), ImageHeader.Parse(Jpeg(1000, 1600)));
        Assert.Equal((800, 1200), ImageHeader.Parse(WebpVp8(800, 1200)));
        Assert.Null(ImageHeader.Parse([1, 2, 3, 4]));
    }

    [Fact]
    public void Storing_and_reading_a_ratio_persists()
    {
        var dir = NewDir();
        var db = Path.Combine(dir, "library.db");
        var store = new CoverRatioStore(db);
        store.Put("https://example.test/a.jpg", 1.25);
        Assert.Equal(1.25, store.Get("https://example.test/a.jpg"));

        var reopened = new CoverRatioStore(db);
        reopened.EnsureLoaded();
        Assert.Equal(1.25, reopened.Get("https://example.test/a.jpg"));
        Assert.Null(reopened.Get("https://example.test/other.jpg"));
    }

    [Fact]
    public void The_snapshot_contains_ratios_stored_earlier()
    {
        var dir = NewDir();
        var db = Path.Combine(dir, "library.db");
        new CoverRatioStore(db).Put("https://example.test/first", 2.2);
        new CoverRatioStore(db).Put("https://example.test/second", 0.9);

        var store = new CoverRatioStore(db);
        store.EnsureLoaded();

        Assert.Equal(2.2, store.Snapshot["https://example.test/first"]);
        Assert.Equal(0.9, store.Snapshot["https://example.test/second"]);
        Assert.Equal(2, store.Snapshot.Count);
    }

    [Fact]
    public void The_backfill_visits_every_cached_cover_once()
    {
        var dir = NewDir();
        var store = new CoverRatioStore(Path.Combine(dir, "library.db"));
        var files = new Dictionary<string, string>();
        foreach (var (name, width, height) in new[] { ("a", 600, 1800), ("b", 400, 600), ("c", 1000, 1000), ("d", 0, 0) })
        {
            var path = Path.Combine(dir, name + ".img");
            File.WriteAllBytes(path, width > 0 ? Png(width, height) : [9, 9, 9, 9]);
            files[name] = path;
        }

        var batches = new List<int>();
        store.BatchLearned += (_, batch) => batches.Add(batch.Count);
        store.BackfillAsync(new List<(string Key, string Path)>
        {
            ("https://example.test/a", files["a"]),
            ("https://example.test/b", files["b"]),
            ("https://example.test/c", files["c"]),
            ("https://example.test/broken", files["d"]),
        }).GetAwaiter().GetResult();

        Assert.Equal(3.0, store.Get("https://example.test/a"));
        Assert.Equal(1.5, store.Get("https://example.test/b"));
        Assert.Equal(1.0, store.Get("https://example.test/c"));
        Assert.Null(store.Get("https://example.test/broken"));
        Assert.Equal(3, batches.Sum());

        var learned = new List<CoverRatioEntry>();
        store.RatioLearned += (_, entry) => learned.Add(entry);
        store.Put("https://example.test/a", 3.0);
        Assert.Empty(learned);
    }

    [Fact]
    public void Ratio_learning_bumps_the_version_and_raises_one_event()
    {
        var dir = NewDir();
        var store = new CoverRatioStore(Path.Combine(dir, "library.db"));
        var learned = new List<CoverRatioEntry>();
        store.RatioLearned += (_, entry) => learned.Add(entry);
        var before = store.Version;

        store.Put("https://example.test/x", 1.4);
        store.Put("https://example.test/x", 1.4);
        store.Put("https://example.test/y", -2);

        Assert.Single(learned);
        Assert.Equal("https://example.test/x", learned[0].Key);
        Assert.Equal(before + 1, store.Version);
    }
}
