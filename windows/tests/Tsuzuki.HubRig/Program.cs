using System.Diagnostics;
using System.Text.Json;
using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;

if (args is ["--relay", var listen, var target, var token])
{
    await EmulatorRelay.RunAsync(int.Parse(listen), int.Parse(target), token);
    return 0;
}

if (args.Length < 2)
{
    Console.Error.WriteLine("usage: HubRig <empty folder> <port> [hub id]\n       HubRig --relay <port for the emulator> <port of the hub> <key>");
    return 2;
}

var folder = Path.GetFullPath(args[0]);
var installed = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Tsuzuki Reader");
if (folder.StartsWith(installed, StringComparison.OrdinalIgnoreCase))
{
    Console.Error.WriteLine("refusing the installed app's data");
    return 2;
}

Directory.CreateDirectory(folder);
using var library = new LibraryDatabase(Path.Combine(folder, "library.db"));
library.Initialise();
if (await library.GetMetaAsync("local_device_id") == "") await library.SetMetaAsync("local_device_id", "pc-" + Guid.NewGuid().ToString("N")[..8]);
await library.SetMetaAsync("pc_name", "Study PC");
if (args.Length > 2) await library.SetMetaAsync("hub_discovery_id", args[2]);

var store = new SqliteLibraryStore(library, source => source != 404);
var rejected = 0;
var handoffs = new List<string>();
store.Changed += (_, e) => { lock (handoffs) handoffs.AddRange(e.Handoffs.Select(h => $"{h.LastPageRead}:{h.Read}")); };
var loopback = Environment.GetEnvironmentVariable("TSUZUKI_HUB_LOOPBACK") == "1";
var hub = await StartAsync(int.Parse(args[1]));
Say(await InfoAsync());

while (Console.ReadLine() is { } line)
{
    var words = line.Split('\t');
    try
    {
        switch (words[0])
        {
            case "info":
                Say(await InfoAsync());
                break;
            case "stop":
                await hub.StopAsync();
                Say(new { });
                break;
            case "start":
                hub = await StartAsync(int.Parse(words[1]));
                Say(await InfoAsync());
                break;
            case "read":
                await store.SetChapterProgressAsync(ChapterId(words[1], words[2]), int.Parse(words[3]), bool.Parse(words[4]));
                Say(new { });
                break;
            case "mark":
                await store.SetChaptersReadAsync([ChapterId(words[1], words[2])], bool.Parse(words[3]));
                Say(new { });
                break;
            case "favourite":
                await store.SetFavoriteAsync(Scalar("SELECT id FROM manga WHERE url = $a", words[1]), bool.Parse(words[2]));
                Say(new { });
                break;
            case "category":
                Say(new { uid = (await store.CreateCategoryAsync(words[1])).Uid });
                break;
            case "categories":
                await store.SetMangaCategoriesAsync(Scalar("SELECT id FROM manga WHERE url = $a", words[1]),
                    words[2].Split(',', StringSplitOptions.RemoveEmptyEntries).Select(long.Parse).ToList());
                Say(new { });
                break;
            case "title":
                Say(Title(words[1]));
                break;
            case "load":
                await SendAsync(Backup.Parser.ParseJson(await File.ReadAllTextAsync(words[1])));
                Say(await InfoAsync());
                break;
            case "seed":
                await SeedAsync(int.Parse(words[1]), int.Parse(words[2]), long.Parse(words[3]));
                Say(await InfoAsync());
                break;
            default:
                Say(new { error = "unknown command" });
                break;
        }
    }
    catch (Exception e)
    {
        Say(new { error = e.Message });
    }
}

await hub.StopAsync();
return 0;

async Task<SyncHub> StartAsync(int port)
{
    var next = new SyncHub(library, store, port, thisPcOnly: loopback);
    next.AuthRejected += (_, _) => Interlocked.Increment(ref rejected);
    await next.StartAsync();
    return next;
}

async Task<object> InfoAsync()
{
    var pairing = hub.GetPairing();
    var process = Process.GetCurrentProcess();
    return new
    {
        link = pairing.DeepLink,
        address = loopback ? $"http://127.0.0.1:{hub.Status.Port}" : pairing.PrimaryUrl,
        key = pairing.ApiKey,
        port = hub.Status.Port,
        id = await library.GetMetaAsync("hub_discovery_id"),
        seq = await library.ReadAsync(library.GetSeq),
        titles = Scalar("SELECT COUNT(*) FROM manga"),
        chapters = Scalar("SELECT COUNT(*) FROM chapter"),
        rejected,
        cpuMs = (long)process.TotalProcessorTime.TotalMilliseconds,
        peakMb = process.PeakWorkingSet64 >> 20,
    };
}

object Title(string url)
{
    using var db = library.Open();
    var manga = Row(db, "SELECT id, favorite, source, title FROM manga WHERE url = $a", url).Single();
    lock (handoffs)
    {
        return new
        {
            title = (string)manga[3],
            source = (long)manga[2],
            favourite = (long)manga[1] == 1,
            categories = Row(db, "SELECT c.name FROM manga_category mc JOIN category c ON c.uid = mc.category_uid JOIN manga m ON m.id = mc.manga_id WHERE m.url = $a ORDER BY c.name", url)
                .Select(r => (string)r[0]),
            chapters = Row(db, "SELECT ch.url, ch.last_page_read, ch.read, ch.version, ch.last_read_at, ch.bookmark FROM chapter ch JOIN manga m ON m.id = ch.manga_id WHERE m.url = $a ORDER BY ch.url", url)
                .ToDictionary(r => (string)r[0], r => new { page = (long)r[1], read = (long)r[2] == 1, version = (long)r[3], lastReadAt = (long)r[4], bookmark = (long)r[5] == 1 }),
            handoffs = handoffs.ToArray(),
        };
    }
}

long ChapterId(string mangaUrl, string chapterUrl) =>
    Scalar("SELECT ch.id FROM chapter ch JOIN manga m ON m.id = ch.manga_id WHERE m.url = $a AND ch.url = $b", mangaUrl, chapterUrl);

long Scalar(string sql, params string[] values)
{
    using var db = library.Open();
    return (long)Row(db, sql, values).Single()[0];
}

static List<object[]> Row(SqliteConnection db, string sql, params string[] values)
{
    using var command = db.CreateCommand();
    command.CommandText = sql;
    for (var i = 0; i < values.Length; i++) command.Parameters.AddWithValue("$" + (char)('a' + i), values[i]);
    using var reader = command.ExecuteReader();
    var rows = new List<object[]>();
    while (reader.Read())
    {
        var row = new object[reader.FieldCount];
        reader.GetValues(row);
        rows.Add(row);
    }
    return rows;
}

async Task SeedAsync(int titles, int chapters, long source)
{
    var backup = new Backup();
    for (var i = 0; i < titles; i++)
    {
        var manga = new BackupManga
        {
            Source = source, Url = $"/seed/{i}", Title = $"Seeded title {i}", Author = $"Author {i % 90}", Artist = $"Artist {i % 70}",
            Description = string.Concat(Enumerable.Range(0, 60).Select(w => $"word{(i * 31 + w * 17) % 977} ")),
            Status = 1, ThumbnailUrl = $"https://example.org/covers/{Guid.NewGuid()}.jpg", DateAdded = 1_700_000_000_000 + i,
            Favorite = true, Version = 1, LastModifiedAt = 1_700_000_000,
        };
        manga.Genre.AddRange(["Action", "Drama", "Slice of Life"]);
        for (var c = 1; c <= chapters; c++)
        {
            manga.Chapters.Add(new BackupChapter
            {
                Url = $"/chapter/{Guid.NewGuid()}", Name = $"Ch.{c}", Scanlator = $"Group {i % 40}", ChapterNumber = c, SourceOrder = chapters - c,
                DateFetch = 1_700_000_000_000 + c, DateUpload = 1_690_000_000_000 + c, Read = c < chapters / 2, Version = 1, LastModifiedAt = 1_700_000_000,
            });
        }
        backup.BackupManga.Add(manga);
    }
    await SendAsync(backup);
}

async Task SendAsync(Backup backup)
{
    using var client = new HttpClient();
    using var request = new HttpRequestMessage(HttpMethod.Post, $"http://127.0.0.1:{hub.Status.Port}/api/sync/v2/merge") { Content = new ByteArrayContent(backup.ToByteArray()) };
    request.Headers.Add("X-API-Token", hub.GetPairing().ApiKey);
    request.Headers.Add("X-Device-ID", "seed");
    request.Headers.Add("X-Sync-Full", "true");
    (await client.SendAsync(request)).EnsureSuccessStatusCode();
}

static void Say(object value) => Console.WriteLine(JsonSerializer.Serialize(value));
