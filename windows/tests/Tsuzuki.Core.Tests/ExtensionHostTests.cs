using System.Text.Json.Nodes;
using Tsuzuki.Core.Extensions;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class ExtensionHostTests
{
    private const string Ready = """echo '{"id":0,"ready":true}'""" + "\n";
    private const string AnswerOne = """read -r line; id=$(echo "$line" | sed 's/.*"id":\([0-9]*\).*/\1/'); echo "{\"id\":$id,\"result\":\"ok\"}" """ + "\n";

    private readonly string _root = Directory.CreateDirectory(Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"))).FullName;

    private ExtensionHost Host(string script)
    {
        Assert.SkipWhen(OperatingSystem.IsWindows(), "the stand-in for the Java runtime is a shell script");
        var runtime = new ExtensionRuntime(_root, Path.Combine(_root, "host.jar"));
        Directory.CreateDirectory(Path.GetDirectoryName(runtime.JavaPath)!);
        File.WriteAllText(runtime.JavaPath, "#!/bin/sh\n" + script);
        File.SetUnixFileMode(runtime.JavaPath, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        return new ExtensionHost(runtime, _root);
    }

    private static async Task Until(Func<bool> condition)
    {
        for (var i = 0; i < 250 && !condition(); i++) await Task.Delay(20, TestContext.Current.CancellationToken);
        Assert.True(condition());
    }

    private static async Task<string?> CallAndLetItEnd(ExtensionHost host)
    {
        var answer = await host.CallAsync("ping", new JsonObject(), TestContext.Current.CancellationToken);
        await Until(() => !host.Running);
        await Task.Delay(100, TestContext.Current.CancellationToken);
        return answer?.GetValue<string>();
    }

    [Fact]
    public async Task ARuntimeThatEndsNormallyIsStartedAgainEveryTime()
    {
        await using var host = Host(Ready + AnswerOne + "exit 0");

        for (var i = 0; i < 5; i++) Assert.Equal("ok", await CallAndLetItEnd(host));
    }

    [Fact]
    public async Task ARuntimeThatKeepsCrashingIsLeftAlone()
    {
        await using var host = Host(Ready + AnswerOne + "exit 3");
        for (var i = 0; i < 3; i++) await CallAndLetItEnd(host);

        var error = await Assert.ThrowsAsync<ExtensionHostException>(() => CallAndLetItEnd(host));

        Assert.Contains("keeps stopping", error.Message);
    }

    [Fact]
    public async Task ARuntimeThatEndsBeforeItIsReadyIsLeftAlone()
    {
        await using var host = Host("exit 0");
        for (var i = 0; i < 3; i++) await Assert.ThrowsAsync<ExtensionHostException>(() => host.StartAsync(TestContext.Current.CancellationToken));
        await Task.Delay(100, TestContext.Current.CancellationToken);

        var error = await Assert.ThrowsAsync<ExtensionHostException>(() => host.StartAsync(TestContext.Current.CancellationToken));

        Assert.Contains("keeps stopping", error.Message);
    }

    [Fact]
    public async Task TheLastWordsOfARuntimeThatStoppedReachTheLog()
    {
        await using var host = Host(Ready + AnswerOne + "(sleep 0.5; echo 'why it stopped' >&2) &\nexit 1");
        await CallAndLetItEnd(host);

        string Log()
        {
            using var reader = new StreamReader(new FileStream(Path.Combine(_root, "host.log"), FileMode.Open, FileAccess.Read, FileShare.ReadWrite));
            return reader.ReadToEnd();
        }

        await Until(() => Log().Contains("why it stopped"));
    }
}
