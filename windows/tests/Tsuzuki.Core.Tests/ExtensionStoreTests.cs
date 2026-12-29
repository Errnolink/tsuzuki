using System.IO.Compression;
using System.Net;
using System.Text;
using Google.Protobuf;
using Tsuzuki.Core.Extensions;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class ExtensionStoreTests
{
    private const string IndexUrl = "https://github.com/keiyoushi/extensions/raw/repo/index.pb";

    private static byte[] Message(Action<CodedOutputStream> write)
    {
        using var buffer = new MemoryStream();
        var output = new CodedOutputStream(buffer);
        write(output);
        output.Flush();
        return buffer.ToArray();
    }

    private static byte[] ProtoIndex() => Message(index =>
    {
        index.WriteTag(1, WireFormat.WireType.LengthDelimited);
        index.WriteString("Keiyoushi");
        index.WriteTag(3, WireFormat.WireType.LengthDelimited);
        index.WriteString("9add655a");
        var extension = Message(e =>
        {
            e.WriteTag(1, WireFormat.WireType.LengthDelimited);
            e.WriteString("Asura Scans");
            e.WriteTag(2, WireFormat.WireType.LengthDelimited);
            e.WriteString("eu.kanade.tachiyomi.extension.en.asurascans");
            e.WriteTag(3, WireFormat.WireType.LengthDelimited);
            e.WriteBytes(ByteString.CopyFrom(Message(r =>
            {
                r.WriteTag(1, WireFormat.WireType.LengthDelimited);
                r.WriteString("https://example.org/tachiyomi-en.asurascans-v1.6.71.apk");
            })));
            e.WriteTag(4, WireFormat.WireType.LengthDelimited);
            e.WriteString("1.6");
            e.WriteTag(5, WireFormat.WireType.Varint);
            e.WriteInt64(71);
            e.WriteTag(6, WireFormat.WireType.LengthDelimited);
            e.WriteString("1.6.71");
            e.WriteTag(7, WireFormat.WireType.Varint);
            e.WriteEnum(3);
            e.WriteTag(8, WireFormat.WireType.LengthDelimited);
            e.WriteBytes(ByteString.CopyFrom(Message(s =>
            {
                s.WriteTag(1, WireFormat.WireType.Varint);
                s.WriteInt64(6247824327199706550);
                s.WriteTag(2, WireFormat.WireType.LengthDelimited);
                s.WriteString("Asura Scans");
                s.WriteTag(3, WireFormat.WireType.LengthDelimited);
                s.WriteString("en");
            })));
            e.WriteTag(99, WireFormat.WireType.LengthDelimited);
            e.WriteString("a field from a newer store format");
        });
        index.WriteTag(101, WireFormat.WireType.LengthDelimited);
        index.WriteBytes(ByteString.CopyFrom(Message(list =>
        {
            list.WriteTag(1, WireFormat.WireType.LengthDelimited);
            list.WriteBytes(ByteString.CopyFrom(extension));
        })));
    });

    private static byte[] Gzip(byte[] data)
    {
        using var output = new MemoryStream();
        using (var gzip = new GZipStream(output, CompressionLevel.Fastest))
        {
            gzip.Write(data);
        }
        return output.ToArray();
    }

    [Fact]
    public void A_gzipped_store_index_lists_its_extensions_with_their_sources_and_content_warning()
    {
        var index = ExtensionIndex.Parse(Gzip(ProtoIndex()), new Uri(IndexUrl));

        Assert.Equal("Keiyoushi", index.Name);
        Assert.Equal("9add655a", index.SigningKey);
        var asura = Assert.Single(index.Extensions);
        Assert.Equal("eu.kanade.tachiyomi.extension.en.asurascans", asura.Package);
        Assert.Equal(71, asura.VersionCode);
        Assert.Equal(ContentWarning.Nsfw, asura.Warning);
        Assert.Equal("en", asura.Language);
        var source = Assert.Single(asura.Sources);
        Assert.Equal(6247824327199706550, source.Id);
    }

    [Fact]
    public void A_legacy_json_index_points_apks_and_icons_next_to_the_index()
    {
        const string json = """
            [{"name":"Tachiyomi: Flame Comics","pkg":"eu.kanade.tachiyomi.extension.en.flamecomics","apk":"tachiyomi-en.flamecomics-v1.4.5.apk",
              "lang":"en","code":5,"version":"1.4.5","nsfw":0,
              "sources":[{"name":"Flame Comics","lang":"en","id":"8531542650987673943","baseUrl":"https://flamecomics.xyz"}]}]
            """;

        var index = ExtensionIndex.Parse(Encoding.UTF8.GetBytes(json), new Uri("https://example.org/repo/index.min.json"));

        var flame = Assert.Single(index.Extensions);
        Assert.Equal("Flame Comics", flame.Name);
        Assert.Equal("https://example.org/repo/apk/tachiyomi-en.flamecomics-v1.4.5.apk", flame.ApkUrl);
        Assert.Equal("https://example.org/repo/icon/eu.kanade.tachiyomi.extension.en.flamecomics.png", flame.IconUrl);
        Assert.Equal(8531542650987673943, flame.Sources[0].Id);
        Assert.True(ExtensionManager.IsSupportedLib(flame.Lib));
    }

    [Fact]
    public async Task A_repo_link_without_a_v2_pointer_opens_the_sibling_legacy_list_with_its_pin()
    {
        const string root = "https://example.org/repo/";
        var site = new FakeWeb(new()
        {
            [root + "repo.json"] = Html("""{"meta":{"name":"Store","signingKeyFingerprint":"abcd"}}"""),
            [root + "index.min.json"] = Html("""[{"name":"Title","pkg":"eu.title","apk":"title.apk","version":"1.6.1","code":1}]"""),
        });

        var (url, index) = await ExtensionStores.ResolveAsync(new HttpClient(site), root + "repo.json", TestContext.Current.CancellationToken);
        Assert.Equal("Store", index.Name);
        Assert.Equal("abcd", index.SigningKey);
        Assert.Equal("https://example.org/repo/apk/title.apk", Assert.Single(index.Extensions).ApkUrl);
        Assert.Equal(root + "repo.json", url.AbsoluteUri);
    }

    [Fact]
    public async Task A_repo_link_with_a_v2_pointer_opens_that_store_with_its_own_pin()
    {
        const string root = "https://example.org/repo/";
        var site = new FakeWeb(new()
        {
            [root + "repo.json"] = Html("""{"index_v2":"v2/index.json","meta":{"name":"Old","signingKeyFingerprint":"abcd"}}"""),
            [root + "v2/index.json"] = Html("""
                {"name":"V2 Store","signingKey":"ef01","extensionList":{"extensions":[
                  {"name":"Title","packageName":"eu.title","resources":{"apkUrl":"apk/title.apk"},"versionName":"1.6.1","versionCode":1}]}}
                """),
        });

        var (url, index) = await ExtensionStores.ResolveAsync(new HttpClient(site), root + "repo.json", TestContext.Current.CancellationToken);
        Assert.Equal("V2 Store", index.Name);
        Assert.Equal("ef01", index.SigningKey);
        Assert.Equal("https://example.org/repo/v2/apk/title.apk", Assert.Single(index.Extensions).ApkUrl);
        Assert.Equal(root + "repo.json", url.AbsoluteUri);
    }

    [Fact]
    public async Task A_legacy_store_can_point_to_a_v2_store_with_a_separate_gzipped_list()
    {
        var store = Message(output =>
        {
            output.WriteTag(1, WireFormat.WireType.LengthDelimited);
            output.WriteString("V2");
            output.WriteTag(3, WireFormat.WireType.LengthDelimited);
            output.WriteString("abc");
            output.WriteTag(102, WireFormat.WireType.LengthDelimited);
            output.WriteString("extensions.pb");
        });
        var proto = new CodedInputStream(ProtoIndex());
        while (WireFormat.GetTagFieldNumber(proto.ReadTag()) != 101) proto.SkipLastField();
        var list = proto.ReadBytes().ToByteArray();
        var site = new FakeWeb(new()
        {
            ["https://example.org/repo.json"] = Html("""{"meta":{"name":"Old","signingKeyFingerprint":"abc"},"index_v2":"v2/index.pb"}"""),
            ["https://example.org/v2/index.pb"] = new(HttpStatusCode.OK) { Content = new ByteArrayContent(store) },
            ["https://example.org/v2/extensions.pb"] = new(HttpStatusCode.OK) { Content = new ByteArrayContent(Gzip(list)) },
        });
        var (_, index) = await ExtensionStores.ResolveAsync(new HttpClient(site), "https://example.org/repo.json", TestContext.Current.CancellationToken);
        Assert.Equal("abc", index.SigningKey);
        Assert.Equal(6247824327199706550, Assert.Single(Assert.Single(index.Extensions).Sources).Id);
    }

    [Fact]
    public void An_embedded_v2_json_list_keeps_resource_links_and_source_ids()
    {
        var data = """
            {"name":"Store","badgeLabel":"S","signingKey":"abc","extensionList":{"extensions":[
              {"name":"Site","packageName":"eu.site","resources":{"apkUrl":"apk/a.apk","iconUrl":"icon/a.png"},
               "extensionLib":"1.6","versionCode":3,"versionName":"1.6.3","contentWarning":"CONTENT_WARNING_NSFW",
               "sources":[{"id":"123456789123456789","name":"Site","language":"en","homeUrl":"https://site.test"}]}
            ]}}
            """u8;
        var index = ExtensionIndex.Parse(data.ToArray(), new Uri("https://example.org/v2/index.json"));
        var entry = Assert.Single(index.Extensions);
        Assert.Equal("https://example.org/v2/apk/a.apk", entry.ApkUrl);
        Assert.Equal("abc", index.SigningKey);
        Assert.Equal(ContentWarning.Nsfw, entry.Warning);
        Assert.Equal(123456789123456789L, Assert.Single(entry.Sources).Id);
    }

    [Fact]
    public void An_unrecognised_store_object_is_not_an_empty_catalog()
    {
        Assert.Throws<InvalidDataException>(() => ExtensionIndex.Parse("""{"error":"missing"}"""u8.ToArray(), new Uri(IndexUrl)));
    }

    [Fact]
    public void A_mihon_add_store_link_opens_the_index_it_carries()
    {
        var url = ExtensionStores.DirectIndex("mihon://extension-store?url=https%3A%2F%2Fgithub.com%2Fkeiyoushi%2Fextensions%2Fraw%2Frepo%2Findex.pb");

        Assert.Equal(IndexUrl, url?.ToString());
    }

    [Fact]
    public async Task Pasting_a_store_website_finds_the_index_through_its_setup_guide()
    {
        var ct = TestContext.Current.CancellationToken;
        var site = new FakeWeb(new Dictionary<string, HttpResponseMessage>
        {
            ["https://keiyoushi.github.io/"] = Html("""<a href="/docs/guides/getting-started">Get started</a>"""),
            ["https://keiyoushi.github.io/docs/guides/getting-started"] =
                Html("""<a href="mihon://extension-store?url=https%3A%2F%2Fgithub.com%2Fkeiyoushi%2Fextensions%2Fraw%2Frepo%2Findex.pb">Add</a>"""),
            [IndexUrl] = new(HttpStatusCode.OK) { Content = new ByteArrayContent(ProtoIndex()) },
        });

        var (indexUrl, index) = await ExtensionStores.ResolveAsync(new HttpClient(site), "https://keiyoushi.github.io/", ct);

        Assert.Equal(IndexUrl, indexUrl.ToString());
        Assert.Equal("Keiyoushi", index.Name);
    }

    [Fact]
    public async Task A_website_without_a_store_is_refused_with_a_hint()
    {
        var ct = TestContext.Current.CancellationToken;
        var site = new FakeWeb(new Dictionary<string, HttpResponseMessage>
        {
            ["https://example.org/"] = Html("<p>Just a blog</p>"),
        });

        var error = await Assert.ThrowsAsync<InvalidDataException>(() => ExtensionStores.ResolveAsync(new HttpClient(site), "example.org", ct));

        Assert.Contains("index.pb", error.Message);
    }

    [Fact]
    public async Task A_title_without_its_extension_finds_it_in_a_store_that_came_with_the_library()
    {
        var ct = TestContext.Current.CancellationToken;
        var (db, _) = TestLib.NewLibrary();
        using (var connection = db.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "INSERT INTO section(kind, key, payload, seq) VALUES ('ext_store', $key, $payload, 1)";
            command.Parameters.AddWithValue("$key", IndexUrl);
            command.Parameters.AddWithValue("$payload", new Tsuzuki.Core.Proto.BackupExtensionStore { IndexUrl = IndexUrl, Name = "Keiyoushi", SigningKey = new string('a', 64) }.ToByteArray());
            command.ExecuteNonQuery();
        }
        var site = new FakeWeb(new Dictionary<string, HttpResponseMessage>
        {
            [IndexUrl] = new(HttpStatusCode.OK) { Content = new ByteArrayContent(ProtoIndex()) },
        });
        var root = Directory.CreateDirectory(Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"))).FullName;
        await using var extensions = new ExtensionManager(root, new HttpClient(site), db, new NoSources(), Path.Combine(root, "host.jar"));

        var offer = await extensions.FindSourceAsync(6247824327199706550, ct);

        Assert.Equal("eu.kanade.tachiyomi.extension.en.asurascans", offer!.Entry.Extension.Package);
        Assert.True(offer.NewStore);
        Assert.Equal(new string('a', 64), offer.Entry.Store.SigningKey);
        Assert.Empty(extensions.Stores);
        Assert.Null(await extensions.FindSourceAsync(12345, ct));
    }

    [Theory]
    [InlineData("NO_SIGNING_KEY")]
    [InlineData("   ")]
    public async Task A_keyless_store_from_a_phone_backup_is_not_given_the_placeholder_as_its_key(string missing)
    {
        var ct = TestContext.Current.CancellationToken;
        var (db, _) = TestLib.NewLibrary();
        using var owned = db;
        const string legacy = "https://example.org/index.min.json";
        var backup = TestLib.Backup();
        foreach (var url in new[] { IndexUrl, legacy })
        {
            backup.BackupExtensionStores.Add(new Tsuzuki.Core.Proto.BackupExtensionStore { IndexUrl = url, Name = "Store", SigningKey = missing });
        }
        await new Tsuzuki.Core.Backup.BackupService(db).RestoreAsync(new MemoryStream(backup.ToByteArray()), ct);
        var site = new FakeWeb(new()
        {
            [IndexUrl] = new(HttpStatusCode.OK) { Content = new ByteArrayContent(ProtoIndex()) },
            [legacy] = Html("""[{"name":"Title","pkg":"eu.title","apk":"title.apk","version":"1.6.1","code":1}]"""),
        });
        var root = Path.GetDirectoryName(db.Path)!;
        await using var extensions = new ExtensionManager(root, new HttpClient(site), db, new NoSources(), Path.Combine(root, "host.jar"));

        Assert.Null((await extensions.AddStoreAsync(legacy, ct)).SigningKey);
        var offer = await extensions.FindSourceAsync(6247824327199706550, ct);
        Assert.Equal("9add655a", offer!.Entry.Store.SigningKey);
    }

    private sealed class NoSources : IExtensionSourceSink
    {
        public bool IsNative(long sourceId) => false;

        public void Register(Tsuzuki.Core.Sources.ISource source)
        {
        }

        public void Unregister(long sourceId)
        {
        }
    }

    [Fact]
    public void Extensions_built_for_a_newer_library_are_not_offered_as_runnable()
    {
        Assert.False(ExtensionManager.IsSupportedLib("1.7"));
        Assert.False(ExtensionManager.IsSupportedLib("1.3"));
        Assert.True(ExtensionManager.IsSupportedLib("1.6"));
    }

    private static HttpResponseMessage Html(string body) => new(HttpStatusCode.OK) { Content = new StringContent(body, Encoding.UTF8, "text/html") };

    private sealed class FakeWeb(Dictionary<string, HttpResponseMessage> pages) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(pages.TryGetValue(request.RequestUri!.ToString(), out var page) ? page : new HttpResponseMessage(HttpStatusCode.NotFound));
    }
}
