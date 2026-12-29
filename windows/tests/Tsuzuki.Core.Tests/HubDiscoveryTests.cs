using System.Net;
using System.Net.Http.Json;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class HubDiscoveryTests(ITestOutputHelper output)
{
    [Fact]
    public async Task Reopening_devices_after_a_network_change_updates_the_running_hub_and_qr()
    {
        var (db, store) = TestLib.NewLibrary();
        using var database = db;
        var host = "192.0.2.11";
        using var hub = new SyncHub(db, store, preferredPort: 0, thisPcOnly: true) { Addresses = port => [$"http://{host}:{port}"] };
        await hub.FollowPhoneAsync(true);
        var first = hub.GetPairing();
        var port = hub.Status.Port;
        var changes = 0;
        hub.StatusChanged += (_, _) => changes++;
        host = "192.0.2.12";
        await hub.FollowPhoneAsync(true);
        var second = hub.GetPairing();

        Assert.Equal($"http://{host}:{port}", second.PrimaryUrl);
        Assert.Contains(Uri.EscapeDataString(second.PrimaryUrl), second.DeepLink);
        Assert.Equal(first.ApiKey, second.ApiKey);
        Assert.Equal(1, changes);
    }

    [Fact]
    public async Task ChallengeProvesEndpointAndCursorWithoutDisclosingEitherCredentialOrLibrary()
    {
        var (db, store) = TestLib.NewLibrary();
        using var database = db;
        using var hub = new SyncHub(db, store, preferredPort: 0);
        await hub.StartAsync();
        var pairing = hub.GetPairing();
        using var http = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{hub.Status.Port}") };
        const string version = "/api/sync/v2/version";
        using var rejected = await http.GetAsync(version);
        Assert.Equal(HttpStatusCode.Unauthorized, rejected.StatusCode);
        Assert.False(rejected.Headers.Contains("X-Tsuzuki-Hub"));
        using var request = new HttpRequestMessage(HttpMethod.Get, version);
        request.Headers.Add("X-API-Token", pairing.ApiKey);
        using var response = await http.SendAsync(request);
        var id = response.Headers.GetValues("X-Tsuzuki-Hub").Single();
        Assert.True(Guid.TryParseExact(id, "N", out _));
        var nonce = Guid.NewGuid().ToString("N");
        var url = $"/.well-known/tsuzuki?nonce={nonce}";
        var binding = $"tsuzuki-v1:{id}:127.0.0.1:{hub.Status.Port}:{nonce}";
        string Sign(string input) => Convert.ToBase64String(HMACSHA256.HashData(Encoding.UTF8.GetBytes(pairing.ApiKey), Encoding.UTF8.GetBytes(input)));
        var before = await http.GetFromJsonAsync<Dictionary<string, string>>(url);
        Assert.Equal(2, before!.Count);
        Assert.Equal(Sign(binding), before["proof"]);
        Assert.Equal(Sign(binding + ":0"), before["cursor"]);
        await store.CreateCategoryAsync("Local");
        var after = await http.GetFromJsonAsync<Dictionary<string, string>>(url);
        Assert.Equal(Sign(binding + ":1"), after!["cursor"]);
        await hub.StopAsync();
        await hub.StartAsync();
        using var check = new HttpRequestMessage(HttpMethod.Get, $"http://127.0.0.1:{hub.Status.Port}{version}");
        check.Headers.Add("X-API-Token", pairing.ApiKey);
        using var restarted = await http.SendAsync(check);
        Assert.Equal(id, restarted.Headers.GetValues("X-Tsuzuki-Hub").Single());
        await hub.StopAsync();
    }

    private static readonly byte[] Browse = [0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0,
        .. Encoding.ASCII.GetBytes("\u0008_tsuzuki\u0004_tcp\u0005local"), 0, 0, 12, 0, 1];

    [Fact]
    public void AnswersOnlyRelevantQuestionsAndRejectsTruncatedOrCyclicNames()
    {
        Assert.True(HubDiscovery.Asked(Browse, "instance", "host"));
        Assert.False(HubDiscovery.Asked(Browse[..^1], "instance", "host"));
        var cyclic = Browse.ToArray();
        cyclic[12] = 0xc0; cyclic[13] = 12;
        Assert.False(HubDiscovery.Asked(cyclic, "instance", "host"));
        var unrelated = Browse.ToArray();
        unrelated[14] = (byte)'x';
        Assert.False(HubDiscovery.Asked(unrelated, "instance", "host"));
        var answer = HubDiscovery.Answer("id", "instance", "host", IPAddress.Loopback, 12345, 330);
        Assert.False(HubDiscovery.Asked(answer, "instance", "host"));
    }

    [Fact]
    public async Task BrowseAndLocalWriteReachAnotherMulticastSocket()
    {
        Assert.SkipUnless(Environment.GetEnvironmentVariable("TSUZUKI_MDNS_TEST") == "1", "Needs IPv4 multicast");
        var (db, store) = TestLib.NewLibrary();
        using var database = db;
        using var hub = new SyncHub(db, store, preferredPort: 0);
        await hub.StartAsync();
        var id = await db.GetMetaAsync("hub_discovery_id");
        var address = IPAddress.Parse(new Uri(hub.Status.Addresses.First()).Host);
        var group = new IPEndPoint(IPAddress.Parse("224.0.0.251"), 5353);
        using var receiver = new UdpClient(AddressFamily.InterNetwork);
        receiver.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        receiver.Client.Bind(new IPEndPoint(IPAddress.Any, group.Port));
        receiver.JoinMulticastGroup(group.Address, address);
        receiver.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface, address.GetAddressBytes());
        async Task<byte[]> Receive(byte[]? previous = null)
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            while (true)
            {
                var bytes = (await receiver.ReceiveAsync(timeout.Token)).Buffer;
                if (bytes.Length < 45 || bytes[2] != 0x84 || !Encoding.ASCII.GetString(bytes).Contains("id=" + id)) continue;
                var offset = 12 + HubDiscovery.Service.Length + 2;
                if (bytes[offset + 7] == 0 || (previous != null && bytes.SequenceEqual(previous))) continue;
                var label = offset + 10;
                var instance = Encoding.ASCII.GetString(bytes, label + 1, bytes[label]);
                Assert.Equal(HubDiscovery.Answer(id, instance + "." + HubDiscovery.Service, $"tz-{id}.local", address, hub.Status.Port, 330), bytes);
                return bytes;
            }
        }
        await receiver.SendAsync(Browse, group);
        var first = await Receive();
        await Task.Delay(300);
        await receiver.SendAsync(Browse, group);
        Assert.Equal(first, await Receive());
        await store.CreateCategoryAsync("Test");
        var changed = await Receive(first);
        output.WriteLine($"mDNS browse: {first.Length} bytes, TCP port {hub.Status.Port}; local write: {changed.Length} bytes, new instance, same hub");
        await hub.StopAsync();
    }
}
