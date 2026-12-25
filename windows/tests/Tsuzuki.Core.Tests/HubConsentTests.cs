using System.Net.Sockets;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class HubConsentTests
{
    [Fact]
    public async Task ThePcListensOnlyForAPhoneThatIsPairedOrBeingPaired()
    {
        var (db, store) = TestLib.NewLibrary();
        using var database = db;
        using var hub = new SyncHub(db, store, preferredPort: 0, thisPcOnly: true);

        await hub.FollowPhoneAsync(pairing: false);
        Assert.False(hub.Status.Running);

        await hub.FollowPhoneAsync(pairing: true);
        var port = hub.Status.Port;
        Assert.True(await AnswersAsync(port));
        await hub.FollowPhoneAsync(pairing: false);
        Assert.False(await AnswersAsync(port));

        await hub.FollowPhoneAsync(pairing: true);
        using var phone = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{hub.Status.Port}") };
        using var request = new HttpRequestMessage(HttpMethod.Post, "/api/sync/v2/merge") { Content = new ByteArrayContent([]) };
        request.Headers.Add("X-API-Token", hub.GetPairing().ApiKey);
        request.Headers.Add("X-Device-ID", "phone");
        request.Headers.Add("X-Device-Name", "Phone");
        request.Headers.Add("X-Sync-Cursor", "0");
        using var response = await phone.SendAsync(request);
        response.EnsureSuccessStatusCode();
        await hub.FollowPhoneAsync(pairing: false);
        Assert.True(hub.Status.Running);
        await hub.StopAsync();
        await hub.FollowPhoneAsync(pairing: false);
        Assert.True(hub.Status.Running);

        await hub.RemoveDeviceAsync("phone");
        await hub.FollowPhoneAsync(pairing: false);
        Assert.False(hub.Status.Running);
    }

    private static async Task<bool> AnswersAsync(int port)
    {
        using var socket = new TcpClient();
        try
        {
            await socket.ConnectAsync("127.0.0.1", port, TestContext.Current.CancellationToken);
            return true;
        }
        catch (SocketException)
        {
            return false;
        }
    }
}
