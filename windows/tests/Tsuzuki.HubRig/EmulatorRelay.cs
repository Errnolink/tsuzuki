using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

/// <summary>
/// Puts a hub on this machine at 10.0.2.2, the address the Android emulator knows it by. The hub proves its
/// identity for the address a phone really connected to, which behind the emulator's own network is another one,
/// so this answers that one question for 10.0.2.2 and passes everything else on.
/// </summary>
internal static class EmulatorRelay
{
    public static async Task RunAsync(int listen, int hub, string token)
    {
        using var client = new HttpClient(new SocketsHttpHandler { UseProxy = false, AllowAutoRedirect = false })
        {
            BaseAddress = new Uri($"http://127.0.0.1:{hub}"),
            Timeout = Timeout.InfiniteTimeSpan,
        };

        async Task<(string Id, long Seq)> AskAsync()
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, "/api/sync/v2/version") { Headers = { { "X-API-Token", token } } };
            using var response = (await client.SendAsync(request)).EnsureSuccessStatusCode();
            using var body = JsonDocument.Parse(await response.Content.ReadAsStreamAsync());
            return (response.Headers.GetValues("X-Tsuzuki-Hub").Single(), body.RootElement.GetProperty("seq").GetInt64());
        }

        string Sign(string input) => Convert.ToBase64String(HMACSHA256.HashData(Encoding.UTF8.GetBytes(token), Encoding.UTF8.GetBytes(input)));

        await AskAsync();
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.Limits.MaxRequestBodySize = null;
            options.Listen(IPAddress.Loopback, listen);
        });
        var app = builder.Build();
        app.Run(async context =>
        {
            Console.WriteLine($"{DateTime.Now:HH:mm:ss.f} {context.Request.Method} {context.Request.Path}");
            if (context.Request.Path == "/.well-known/tsuzuki")
            {
                var (id, seq) = await AskAsync();
                var binding = $"tsuzuki-v1:{id}:10.0.2.2:{listen}:{context.Request.Query["nonce"]}";
                await context.Response.WriteAsJsonAsync(new { proof = Sign(binding), cursor = Sign($"{binding}:{seq}") });
                return;
            }

            using var request = new HttpRequestMessage(new HttpMethod(context.Request.Method), context.Request.Path + context.Request.QueryString.ToString());
            if (HttpMethods.IsPost(context.Request.Method)) request.Content = new StreamContent(context.Request.Body);
            foreach (var (name, values) in context.Request.Headers)
            {
                if (name is "Host" or "Connection" or "Transfer-Encoding") continue;
                if (!request.Headers.TryAddWithoutValidation(name, values.ToArray())) request.Content?.Headers.TryAddWithoutValidation(name, values.ToArray());
            }

            using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, context.RequestAborted);
            context.Response.StatusCode = (int)response.StatusCode;
            foreach (var (name, values) in response.Headers.Concat(response.Content.Headers))
            {
                if (name is not ("Transfer-Encoding" or "Connection")) context.Response.Headers[name] = values.ToArray();
            }
            await response.Content.CopyToAsync(context.Response.Body, context.RequestAborted);
        });
        Console.WriteLine($"ready http://10.0.2.2:{listen}");
        await app.RunAsync();
    }
}
