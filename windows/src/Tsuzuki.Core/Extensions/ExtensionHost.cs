using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Tsuzuki.Core.Extensions;

public sealed class ExtensionHostException(string message, string kind) : Exception(message)
{
    public string Kind { get; } = kind;
}

public sealed class ExtensionHost : IAsyncDisposable
{
    private static readonly TimeSpan StartTimeout = TimeSpan.FromSeconds(90);
    private static readonly TimeSpan CallTimeout = TimeSpan.FromSeconds(60);

    private readonly ExtensionRuntime runtime;
    private readonly string dataRoot;
    private readonly SemaphoreSlim startGate = new(1, 1);
    private readonly ConcurrentDictionary<long, TaskCompletionSource<JsonNode?>> pending = new();
    private readonly List<DateTimeOffset> crashes = [];
    private Process? process;
    private HostLog? log;
    private Task? ready;
    private long nextId;

    public ExtensionHost(ExtensionRuntime runtime, string dataRoot)
    {
        this.runtime = runtime;
        this.dataRoot = dataRoot;
    }

    public int Generation { get; private set; }

    public bool Running => process is { HasExited: false };

    public async Task<int> StartAsync(CancellationToken ct = default)
    {
        await EnsureStartedAsync(ct).ConfigureAwait(false);
        return Generation;
    }

    public async Task<JsonNode?> CallAsync(string op, JsonObject args, CancellationToken ct = default)
    {
        await EnsureStartedAsync(ct).ConfigureAwait(false);
        var id = Interlocked.Increment(ref nextId);
        var completion = new TaskCompletionSource<JsonNode?>(TaskCreationOptions.RunContinuationsAsynchronously);
        pending[id] = completion;
        var line = new JsonObject { ["id"] = id, ["op"] = op, ["args"] = args }.ToJsonString();
        try
        {
            var target = process ?? throw new ExtensionHostException("The extension runtime isn't running.", "runtime");
            lock (target)
            {
                target.StandardInput.WriteLine(line);
                target.StandardInput.Flush();
            }
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(op is "load" ? StartTimeout : CallTimeout);
            return await completion.Task.WaitAsync(timeout.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            throw new HttpRequestException($"The extension took too long to answer ({op}).");
        }
        catch (IOException e)
        {
            throw new ExtensionHostException("The extension runtime stopped: " + e.Message, "runtime");
        }
        finally
        {
            pending.TryRemove(id, out _);
        }
    }

    private async Task EnsureStartedAsync(CancellationToken ct)
    {
        if (Running && ready is { IsCompletedSuccessfully: true })
        {
            return;
        }
        await startGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (Running && ready is { IsCompletedSuccessfully: true })
            {
                return;
            }
            lock (crashes)
            {
                crashes.RemoveAll(c => DateTimeOffset.UtcNow - c > TimeSpan.FromMinutes(10));
                if (crashes.Count >= 3)
                {
                    throw new ExtensionHostException("The extension runtime keeps stopping. Restart Tsuzuki to try again.", "runtime");
                }
            }
            Start();
            await ready!.WaitAsync(StartTimeout, ct).ConfigureAwait(false);
        }
        finally
        {
            startGate.Release();
        }
    }

    private void Start()
    {
        Directory.CreateDirectory(dataRoot);
        var info = new ProcessStartInfo(runtime.JavaPath)
        {
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardInputEncoding = new UTF8Encoding(false),
            WorkingDirectory = dataRoot,
        };
        foreach (var arg in new[]
        {
            "-Xmx768m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8", "-Djava.awt.headless=true",
            "-cp", runtime.HostJar + Path.PathSeparator + runtime.ServerJar,
            "tsuzuki.host.Main", Path.Combine(dataRoot, "host"),
        })
        {
            info.ArgumentList.Add(arg);
        }
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var proc = new Process { StartInfo = info, EnableRaisingEvents = true };
        var logPath = Path.Combine(dataRoot, "host.log");
        var hostLog = new HostLog(logPath);
        proc.ErrorDataReceived += (_, e) =>
        {
            if (e.Data is { } text)
            {
                hostLog.Write(text);
            }
            else
            {
                hostLog.Dispose();
            }
        };
        proc.OutputDataReceived += (_, e) => OnLine(e.Data, started);
        proc.Exited += (_, _) =>
        {
            if (!started.Task.IsCompletedSuccessfully || !EndedNormally(proc))
            {
                lock (crashes)
                {
                    crashes.Add(DateTimeOffset.UtcNow);
                }
            }
            started.TrySetException(new ExtensionHostException("The extension runtime exited while starting. See extensions/host.log.", "runtime"));
            foreach (var call in pending.Values)
            {
                call.TrySetException(new ExtensionHostException("The extension runtime stopped.", "runtime"));
            }
        };
        try
        {
            if (!proc.Start())
            {
                throw new ExtensionHostException("The extension runtime couldn't start.", "runtime");
            }
        }
        catch
        {
            hostLog.Dispose();
            throw;
        }
        proc.BeginOutputReadLine();
        proc.BeginErrorReadLine();
        process = proc;
        log = hostLog;
        ready = started.Task;
        Generation++;
    }

    private static bool EndedNormally(Process ended)
    {
        try
        {
            return ended.ExitCode == 0;
        }
        catch (InvalidOperationException)
        {
            return true;
        }
    }

    private void OnLine(string? line, TaskCompletionSource started)
    {
        if (string.IsNullOrWhiteSpace(line) || line[0] != '{')
        {
            return;
        }
        JsonNode? message;
        try
        {
            message = JsonNode.Parse(line);
        }
        catch (JsonException)
        {
            return;
        }
        if (message is not JsonObject obj)
        {
            return;
        }
        var id = obj["id"]?.GetValue<long>() ?? -1;
        if (id == 0 && obj["ready"] is not null)
        {
            started.TrySetResult();
            return;
        }
        if (!pending.TryGetValue(id, out var completion))
        {
            return;
        }
        if (obj["error"] is { } error)
        {
            var kind = obj["kind"]?.GetValue<string>() ?? "source";
            var text = error.GetValue<string>();
            completion.TrySetException(kind == "network" ? new HttpRequestException(text) : new ExtensionHostException(Explain(kind, text), kind));
            return;
        }
        completion.TrySetResult(obj["result"]?.DeepClone());
    }

    private static string Explain(string kind, string text) => kind switch
    {
        "outdated" => "This extension needs a newer version of Tsuzuki.",
        "unsupported" => "This extension uses something Tsuzuki can't run on a PC yet.",
        "blocked" => "The site asks for a browser check, which Tsuzuki can't answer on a PC yet.",
        _ => text,
    };

    public async ValueTask DisposeAsync()
    {
        if (process is { HasExited: false } running)
        {
            try
            {
                running.StandardInput.Close();
                await running.WaitForExitAsync(new CancellationTokenSource(TimeSpan.FromSeconds(2)).Token).ConfigureAwait(false);
            }
            catch (Exception e) when (e is OperationCanceledException or IOException or InvalidOperationException)
            {
            }
            if (!running.HasExited)
            {
                running.Kill(entireProcessTree: true);
            }
        }
        process?.Dispose();
        log?.Dispose();
    }

    private sealed class HostLog(string path) : IDisposable
    {
        private readonly StreamWriter writer = new(new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.ReadWrite)) { AutoFlush = true };
        private bool closed;

        public void Write(string line)
        {
            lock (writer)
            {
                if (!closed)
                {
                    writer.WriteLine(line);
                }
            }
        }

        public void Dispose()
        {
            lock (writer)
            {
                closed = true;
                writer.Dispose();
            }
        }
    }
}
