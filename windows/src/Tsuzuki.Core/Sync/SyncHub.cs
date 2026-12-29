using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Google.Protobuf;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Connections;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Storage;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Sync;

/// <summary>
/// SyncYomi protocol v2 server on Kestrel, bound to all IPv4 interfaces. Endpoints,
/// headers, status codes and merge behaviour follow docs/research/desktop-v2/01-sync-hub-spec.md.
/// </summary>
public sealed class SyncHub : ISyncHub, IDisposable
{
    private const string HeaderDeviceId = "X-Device-ID";
    private const string HeaderCursor = "X-Sync-Cursor";
    private const string HeaderFull = "X-Sync-Full";
    private const string HeaderFullRequested = "X-Sync-Full-Requested";
    private const string HeaderChanged = "X-Sync-Changed";
    private const string HeaderDeletedCategories = "X-Sync-Deleted-Categories";
    private const string HeaderSyncCaps = "X-Sync-Caps";
    private const string HeaderSyncSince = "X-Sync-Since";
    private const string CapChapterDelta = "chapter-delta";
    private const string CapVersionWait = "version-wait";
    private const int MaxDeviceIdLength = 128;
    private const long DefaultMaxBodyBytes = 64L * 1024 * 1024;

    private readonly LibraryDatabase _db;
    private readonly SqliteLibraryStore _store;
    private readonly long _maxBodyBytes;
    private readonly AttemptWindow _authFailures = new(10);
    private readonly AttemptWindow _challenges = new(30);
    private readonly JsonSerializerOptions _eventJson = new() { PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower };

    private WebApplication? _app;
    private HubStatus _status = new(false, 0, Array.Empty<string>(), null);
    private TaskCompletionSource _seqSignal = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private const int MaxVersionWaitSeconds = 30;
    private static readonly TimeSpan VersionRecheck = TimeSpan.FromSeconds(1);
    private static readonly TimeSpan StopGrace = TimeSpan.FromSeconds(2);
    private readonly object _keyGate = new();
    private string? _apiKey;
    private string? _pcName;
    private string _hubId = "";
    private HubDiscovery? _discovery;
    private readonly SemaphoreSlim _followGate = new(1, 1);
    private readonly bool _thisPcOnly;
    private readonly bool _merge;
    private readonly object _debounceGate = new();
    private Timer? _progressDebounceTimer;
    private long _debounceGeneration;
    private static readonly TimeSpan WarmDelay = TimeSpan.FromSeconds(30);
    private Timer? _warmTimer;
    private int _warmStarted;

    private void SignalSeq()
    {
        _discovery?.Schedule();
        lock (_debounceGate)
        {
            _debounceGeneration++;
            _progressDebounceTimer?.Dispose();
            _progressDebounceTimer = null;
        }
        Interlocked.Exchange(ref _seqSignal, new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously)).TrySetResult();
    }

    private bool ProgressPending
    {
        get
        {
            lock (_debounceGate) return _progressDebounceTimer != null;
        }
    }

    private void DebounceSignalSeq()
    {
        lock (_debounceGate)
        {
            _debounceGeneration++;
            _progressDebounceTimer?.Dispose();
            var generation = _debounceGeneration;
            _progressDebounceTimer = new Timer(_ =>
            {
                lock (_debounceGate)
                {
                    if (generation != _debounceGeneration) return;
                    _progressDebounceTimer?.Dispose();
                    _progressDebounceTimer = null;
                }
                _discovery?.Schedule();
                Interlocked.Exchange(ref _seqSignal, new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously)).TrySetResult();
            }, null, TimeSpan.FromSeconds(3), Timeout.InfiniteTimeSpan);
        }
    }

    public SyncHub(LibraryDatabase db, SqliteLibraryStore store, int preferredPort = 7351, long maxBodyBytes = DefaultMaxBodyBytes, bool thisPcOnly = false,
        bool mergeExchange = MergeSync.Enabled)
    {
        _thisPcOnly = thisPcOnly;
        _merge = mergeExchange;
        _db = db;
        _store = store;
        PreferredPort = preferredPort;
        _maxBodyBytes = maxBodyBytes;
    }

    private void OnLibraryChanged(object? sender, LibraryChangedEventArgs e)
    {
        if (e.IsProgressOnly) DebounceSignalSeq();
        else SignalSeq();
    }

    public int PreferredPort { get; }

    public HubStatus Status => _status;
    internal Func<int, IReadOnlyList<string>> Addresses { get; init; } = port => LanAddresses(port);

    public event EventHandler<DeviceSyncedEventArgs>? DeviceSynced;

    public event EventHandler? StatusChanged;

    public event EventHandler? AuthRejected;

    public Task StartAsync(CancellationToken ct = default) => Task.Run(() => StartCoreAsync(ct), ct);

    public async Task FollowPhoneAsync(bool pairing, CancellationToken ct = default)
    {
        await _followGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (pairing || (await GetDevicesAsync(ct).ConfigureAwait(false)).Count > 0)
            {
                await StartAsync(ct).ConfigureAwait(false);
            }
            else
            {
                await StopAsync().ConfigureAwait(false);
            }
        }
        finally
        {
            _followGate.Release();
        }
    }

    private async Task StartCoreAsync(CancellationToken ct)
    {
        if (_app != null)
        {
            RefreshAddresses();
            return;
        }
        EnsureApiKey();
        PcName();
        _hubId = await _db.WriteAsync(db =>
        {
            var id = _db.GetMeta(db, "hub_discovery_id");
            if (id.Length == 0)
            {
                id = Guid.NewGuid().ToString("N");
                _db.SetMeta(db, "hub_discovery_id", id);
            }
            if (_merge) MergeState.Ensure(db);
            return id;
        }).ConfigureAwait(false);
        Exception? failure = null;
        for (var offset = 0; offset <= 20; offset++)
        {
            var port = PreferredPort + offset;
            WebApplication? app = null;
            try
            {
                app = BuildApp(port);
                await app.StartAsync(ct).ConfigureAwait(false);
                var boundPort = ActualPort(app, port);
                _app = app;
                _status = new HubStatus(true, boundPort, Addresses(boundPort), null);
                _store.Changed += OnLibraryChanged;
                if (!_thisPcOnly) NetworkChange.NetworkAddressChanged += OnNetworkAddressChanged;
                _discovery = _thisPcOnly ? null : new HubDiscovery(_hubId, boundPort, () =>
                {
                    using var db = _db.Open();
                    return _db.GetSeq(db);
                }, () => LanAddresses(boundPort, localOnly: true).Select(url => IPAddress.Parse(new Uri(url).Host)));
                StatusChanged?.Invoke(this, EventArgs.Empty);
                ScheduleWarmSnapshot();
                return;
            }
            catch (Exception ex) when (ex is AddressInUseException or IOException or SocketException)
            {
                failure = ex;
                if (app != null) await app.DisposeAsync().ConfigureAwait(false);
            }
        }
        _status = new HubStatus(false, 0, Array.Empty<string>(), failure?.Message ?? "no free port");
        StatusChanged?.Invoke(this, EventArgs.Empty);
        throw new InvalidOperationException("could not bind the sync hub", failure);
    }

    private void OnNetworkAddressChanged(object? sender, EventArgs e) => RefreshAddresses();

    private void RefreshAddresses()
    {
        var before = Volatile.Read(ref _status);
        if (!before.Running) return;
        var addresses = Addresses(before.Port);
        if (before.Addresses.SequenceEqual(addresses)) return;
        var after = before with { Addresses = addresses };
        if (!ReferenceEquals(Interlocked.CompareExchange(ref _status, after, before), before)) return;
        _discovery?.Schedule();
        StatusChanged?.Invoke(this, EventArgs.Empty);
    }

    private void ScheduleWarmSnapshot()
    {
        Volatile.Write(ref _warmStarted, 0);
        var timer = new Timer(_ => BeginWarmSnapshot(), null, Timeout.InfiniteTimeSpan, Timeout.InfiniteTimeSpan);
        Interlocked.Exchange(ref _warmTimer, timer)?.Dispose();
        timer.Change(WarmDelay, Timeout.InfiniteTimeSpan);
    }

    private void BeginWarmSnapshot()
    {
        if (Interlocked.Exchange(ref _warmStarted, 1) != 0) return;
        Interlocked.Exchange(ref _warmTimer, null)?.Dispose();
        _ = new SyncEngine(_db, _store, _merge).BeginWarmSnapshot();
    }

    public async Task StopAsync()
    {
        if (_app == null) return;
        var app = _app;
        _app = null;
        _store.Changed -= OnLibraryChanged;
        if (!_thisPcOnly) NetworkChange.NetworkAddressChanged -= OnNetworkAddressChanged;
        Interlocked.Exchange(ref _discovery, null)?.Dispose();
        SignalSeq();
        Interlocked.Exchange(ref _warmTimer, null)?.Dispose();
        using (var stop = new CancellationTokenSource(StopGrace))
        {
            await app.StopAsync(stop.Token).ConfigureAwait(false);
        }
        await app.DisposeAsync().ConfigureAwait(false);
        _status = new HubStatus(false, 0, Array.Empty<string>(), null);
        StatusChanged?.Invoke(this, EventArgs.Empty);
    }

    public PairingInfo GetPairing()
    {
        var key = EnsureApiKey();
        var name = PcName();
        var status = Volatile.Read(ref _status);
        var port = status.Running ? status.Port : PreferredPort;
        var urls = status.Running ? status.Addresses : Addresses(port);
        var primary = urls.Count > 0 ? urls[0] : $"http://127.0.0.1:{port}";
        var link = "tsuzuki://pair?host=" + Uri.EscapeDataString(primary)
            + "&key=" + Uri.EscapeDataString(key)
            + "&name=" + Uri.EscapeDataString(name);
        return new PairingInfo(name, primary, urls, key, link);
    }

    public async Task<PairingInfo> RegenerateKeyAsync(CancellationToken ct = default)
    {
        var key = NewApiKey();
        await _db.SetMetaAsync("api_key", key).ConfigureAwait(false);
        lock (_keyGate) _apiKey = key;
        return GetPairing();
    }

    public Task<IReadOnlyList<SyncDevice>> GetDevicesAsync(CancellationToken ct = default) =>
        _db.ReadAsync(db => (IReadOnlyList<SyncDevice>)db.Query(
                "SELECT id, name, last_seen, cursor FROM device ORDER BY last_seen DESC")
            .Select(r => new SyncDevice(r.Text("id"), r.Text("name"), r.Long("last_seen"), r.Long("cursor")))
            .ToList(), ct);
    public Task RemoveDeviceAsync(string deviceId, CancellationToken ct = default) =>
        _db.WriteAsync(db =>
        {
            db.ExecuteNonQuery("DELETE FROM device WHERE id = $id", ("$id", deviceId));
            if (_merge)
            {
                MergeState.Ensure(db);
                MergeState.ForgetDevice(db, deviceId);
            }
            return 0;
        });

    internal string PcName()
    {
        lock (_keyGate)
        {
            if (_pcName != null) return _pcName;
            var stored = _db.WriteAsync(db =>
            {
                var value = _db.GetMeta(db, "pc_name");
                if (value.Length == 0)
                {
                    value = Environment.MachineName;
                    _db.SetMeta(db, "pc_name", value);
                }
                return value;
            }).GetAwaiter().GetResult();
            _pcName = stored;
            return stored;
        }
    }

    internal string EnsureApiKey()
    {
        lock (_keyGate)
        {
            if (_apiKey != null) return _apiKey;
            var existing = _db.WriteAsync(db =>
            {
                var value = _db.GetMeta(db, "api_key");
                if (value.Length == 0)
                {
                    value = NewApiKey();
                    _db.SetMeta(db, "api_key", value);
                }
                return value;
            }).GetAwaiter().GetResult();
            _apiKey = existing;
            return existing;
        }
    }

    private static string NewApiKey()
    {
        const string alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        var groups = new string[7];
        for (var group = 0; group < groups.Length; group++)
        {
            groups[group] = RandomNumberGenerator.GetString(alphabet, 4);
        }
        return string.Join('-', groups);
    }

    private static int ActualPort(WebApplication app, int requested)
    {
        var features = ((IApplicationBuilder)app).ServerFeatures;
        var addresses = features.Get<Microsoft.AspNetCore.Hosting.Server.Features.IServerAddressesFeature>()?.Addresses;
        foreach (var address in addresses ?? Array.Empty<string>())
        {
            if (Uri.TryCreate(address, UriKind.Absolute, out var uri)) return uri.Port;
        }
        return requested;
    }

    private WebApplication BuildApp(int port)
    {
        var builder = WebApplication.CreateSlimBuilder(new WebApplicationOptions { Args = Array.Empty<string>() });
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.Limits.MaxRequestBodySize = _maxBodyBytes + 1;
            options.Listen(_thisPcOnly ? IPAddress.Loopback : IPAddress.Any, port);
        });

        var app = builder.Build();
        app.Use(async (ctx, next) => await InvokeAuth(ctx, next).ConfigureAwait(false));
        MapEndpoints(app);
        return app;
    }

    private void MapEndpoints(WebApplication app)
    {
        // A DNS-SD answer is not authority to send a bearer token to a new address.
        // Return only a challenge response, never the cursor or any library data.
        // Binding to the accepted socket prevents relaying a challenge to another IP.
        app.MapGet("/.well-known/tsuzuki", async ctx =>
        {
            if (!_challenges.Allow(ctx.Connection.RemoteIpAddress))
            {
                ctx.Response.StatusCode = StatusCodes.Status429TooManyRequests;
                return;
            }
            var nonce = ctx.Request.Query["nonce"].ToString();
            if (nonce.Length != 32 || !nonce.All(Uri.IsHexDigit))
            {
                ctx.Response.StatusCode = 400;
                return;
            }
            var binding = $"tsuzuki-v1:{_hubId}:{ctx.Connection.LocalIpAddress}:{ctx.Connection.LocalPort}:{nonce}";
            var key = Encoding.UTF8.GetBytes(EnsureApiKey());
            string Sign(string input) => Convert.ToBase64String(HMACSHA256.HashData(key, Encoding.UTF8.GetBytes(input)));
            var seq = await _db.ReadAsync(db => _db.GetSeq(db)).ConfigureAwait(false);
            ctx.Response.Headers.CacheControl = "no-store";
            await ctx.Response.WriteAsJsonAsync(new { proof = Sign(binding), cursor = Sign($"{binding}:{seq}") }).ConfigureAwait(false);
        });

        app.MapGet("/api/sync/v2/capabilities", async ctx =>
        {
            BeginWarmSnapshot();
            var seq = await _db.ReadAsync(db => _db.GetSeq(db)).ConfigureAwait(false);
            var caps = _merge
                ? new[] { CapChapterDelta, CapVersionWait, MergeSync.Capability }
                : new[] { CapChapterDelta, CapVersionWait };
            ctx.Response.Headers[HeaderSyncCaps] = string.Join(',', caps);
            await ctx.Response.WriteAsJsonAsync(new
            {
                version = 2,
                merge = "/api/sync/v2/merge",
                snapshot = "/api/sync/v2/snapshot",
                seq,
                caps,
            }).ConfigureAwait(false);
        });

        app.MapGet("/api/sync/v2/version", async ctx =>
        {
            var since = long.TryParse(ctx.Request.Query["since"], out var s) ? s : (long?)null;
            var waitSeconds = int.TryParse(ctx.Request.Query["wait"], out var w) ? Math.Clamp(w, 0, MaxVersionWaitSeconds) : 0;
            var deadline = DateTime.UtcNow.AddSeconds(waitSeconds);
            using var abort = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted, app.Lifetime.ApplicationStopping);
            long seq;
            bool? aheadAtStart = null;
            var signalled = false;
            while (true)
            {
                var signal = _seqSignal.Task;
                seq = await _db.ReadAsync(db => _db.GetSeq(db)).ConfigureAwait(false);
                aheadAtStart ??= since is not null && seq > since;
                var remaining = deadline - DateTime.UtcNow;
                var published = seq > since && !ProgressPending && (aheadAtStart == true || signalled);
                if (since is null || published || remaining <= TimeSpan.Zero || abort.IsCancellationRequested) break;
                await Task.WhenAny(signal, Task.Delay(remaining < VersionRecheck ? remaining : VersionRecheck, abort.Token)).ConfigureAwait(false);
                if (signal.IsCompleted) signalled = true;
            }
            ctx.Response.ContentType = "application/json";
            await ctx.Response.WriteAsync("{\"seq\":" + seq.ToString() + "}").ConfigureAwait(false);
        });

        app.MapPost("/api/sync/v2/merge", async ctx =>
        {
            var deviceId = Header(ctx, HeaderDeviceId);
            if (deviceId.Length == 0 || deviceId.Length > MaxDeviceIdLength)
            {
                await BadRequest(ctx, "missing or invalid " + HeaderDeviceId).ConfigureAwait(false);
                return;
            }
            if (!TryParseCursor(Header(ctx, HeaderCursor), out var cursor))
            {
                await BadRequest(ctx, "invalid " + HeaderCursor).ConfigureAwait(false);
                return;
            }
            if (!TryParseDeletedCategories(Header(ctx, HeaderDeletedCategories), out var deleted))
            {
                await BadRequest(ctx, "invalid " + HeaderDeletedCategories).ConfigureAwait(false);
                return;
            }
            long? changedSince = long.TryParse(Header(ctx, HeaderSyncSince), out var since) && since >= 0 ? since : null;
            var (body, bodyError) = await ReadBody(ctx).ConfigureAwait(false);
            if (bodyError != null)
            {
                await WriteError(ctx, bodyError.Value).ConfigureAwait(false);
                return;
            }

            using var busy = _db.Activity.Enter();
            BackupMessage incoming;
            try
            {
                incoming = DecodeBackup(body.Buffer, body.Length);
            }
            catch (InvalidProtocolBufferException)
            {
                await BadRequest(ctx, "body is not a valid backup").ConfigureAwait(false);
                return;
            }

            var deviceName = Header(ctx, "X-Device-Name");
            var chapterDelta = Header(ctx, HeaderSyncCaps)
                .Split(',')
                .Any(cap => cap.Trim().Equals(CapChapterDelta, StringComparison.OrdinalIgnoreCase));
            var requestId = Header(ctx, MergeSync.HeaderRequestId);
            var engine = new SyncEngine(_db, _store, _merge);
            EngineResult result;
            try
            {
                result = await engine.Merge(deviceId, deviceName, incoming, cursor,
                    string.Equals(Header(ctx, HeaderFull), "true", StringComparison.OrdinalIgnoreCase), deleted, body.Buffer.AsMemory(0, body.Length), chapterDelta, changedSince,
                    _merge ? new SyncExchange(MergeSync.Announced(Header(ctx, HeaderSyncCaps)), requestId) : null).ConfigureAwait(false);
            }
            catch (InvalidDataException)
            {
                await BadRequest(ctx, "body is not a valid backup").ConfigureAwait(false);
                return;
            }

            var data = result.Wire ?? result.Backup.ToByteArray();
            ctx.Response.Headers[HeaderCursor] = result.Cursor.ToString();
            ctx.Response.Headers[HeaderChanged] = result.Changed ? "true" : "false";
            if (result.Categories) ctx.Response.Headers["X-Sync-Categories"] = "true";
            if (result.FullRequested) ctx.Response.Headers[HeaderFullRequested] = "true";
            ctx.Response.Headers.ETag = "seq=" + result.Cursor;
            if (_merge)
            {
                // A partner drops an answer by these: not its request, or not the cursor it asked from.
                ctx.Response.Headers[MergeSync.HeaderForm] = MergeSync.Announced(Header(ctx, HeaderSyncCaps)) ? MergeSync.NativeForm : MergeSync.LegacyForm;
                ctx.Response.Headers[MergeSync.HeaderBase] = cursor.ToString();
                if (requestId.Length > 0) ctx.Response.Headers[MergeSync.HeaderRequestId] = requestId;
            }
            if (!result.Replayed) OnMerged(deviceId, deviceName, result);
            SignalSeq();
            await WriteBackup(ctx, data, result.WireGzip).ConfigureAwait(false);
        });

        app.MapGet("/api/sync/v2/snapshot", async ctx =>
        {
            if (!TryParseCursor(Header(ctx, HeaderCursor), out var cursor))
            {
                await BadRequest(ctx, "invalid " + HeaderCursor).ConfigureAwait(false);
                return;
            }
            var form = _merge ? (MergeSync.Announced(Header(ctx, HeaderSyncCaps)) ? MergeSync.NativeForm : MergeSync.LegacyForm) : null;
            var engine = new SyncEngine(_db, _store, _merge);
            var (snapshot, wire, wireGzip, seq) = engine.Snapshot(form);
            if (snapshot == null && wire == null)
            {
                ctx.Response.StatusCode = 404;
                return;
            }
            if (form is not null) ctx.Response.Headers[MergeSync.HeaderForm] = form;
            ctx.Response.Headers[HeaderCursor] = seq.ToString();
            ctx.Response.Headers.ETag = "seq=" + seq;
            if (cursor != 0 && cursor == seq)
            {
                ctx.Response.StatusCode = 304;
                return;
            }
            var data = wire ?? snapshot!.ToByteArray();
            await WriteBackup(ctx, data, wireGzip).ConfigureAwait(false);
        });

        app.MapPost("/api/sync/event", async ctx =>
        {
            EventBody? body;
            try
            {
                body = await JsonSerializer.DeserializeAsync<EventBody>(ctx.Request.Body, _eventJson).ConfigureAwait(false);
            }
            catch (JsonException)
            {
                await BadRequest(ctx, "invalid JSON body").ConfigureAwait(false);
                return;
            }
            if (body == null || body.Event is null || body.Event.Length == 0)
            {
                await BadRequest(ctx, "event is required").ConfigureAwait(false);
                return;
            }
            if (!IsValidEvent(body.Event))
            {
                await BadRequest(ctx, "invalid sync event").ConfigureAwait(false);
                return;
            }
            ctx.Response.StatusCode = 204;
        });
    }

    private async Task InvokeAuth(HttpContext ctx, Func<Task> next)
    {
        var host = ctx.Request.Host.Host;
        var origin = ctx.Request.Headers.Origin;
        var localHost = IPAddress.TryParse(host.Trim('[', ']'), out var ip)
            ? ip.Equals(ctx.Connection.LocalIpAddress)
            : host.Equals("localhost", StringComparison.OrdinalIgnoreCase)
                || host.Equals(Environment.MachineName, StringComparison.OrdinalIgnoreCase)
                || host.Equals(Environment.MachineName + ".local", StringComparison.OrdinalIgnoreCase);
        var api = ctx.Request.Path.StartsWithSegments("/api");
        var foreignOrigin = origin.Count > 0 && !string.Equals(origin.ToString(), $"{ctx.Request.Scheme}://{ctx.Request.Host}", StringComparison.OrdinalIgnoreCase);
        if (foreignOrigin || (!api && !localHost))
        {
            ctx.Response.StatusCode = StatusCodes.Status403Forbidden;
            return;
        }
        if (!api)
        {
            await next().ConfigureAwait(false);
            return;
        }
        var status = _authFailures.Authenticate(ctx.Connection.RemoteIpAddress, Header(ctx, "X-API-Token"), EnsureApiKey());
        if (status != StatusCodes.Status200OK)
        {
            if (status == StatusCodes.Status401Unauthorized) AuthRejected?.Invoke(this, EventArgs.Empty);
            ctx.Response.StatusCode = status;
            ctx.Response.ContentType = "text/plain";
            await ctx.Response.WriteAsync(status == 401 ? "Unauthorized" : "too many failed attempts").ConfigureAwait(false);
            return;
        }
        ctx.Response.Headers["X-Tsuzuki-Hub"] = _hubId;
        await next().ConfigureAwait(false);
    }

    private sealed class AttemptWindow(int limit)
    {
        private readonly Dictionary<IPAddress, (int Count, long Start)> entries = [];
        private const int WindowMs = 60_000;
        private long sweepAt;

        public bool Allow(IPAddress? address) => Authenticate(address, "", null) == StatusCodes.Status200OK;

        public int Authenticate(IPAddress? address, string provided, string? expected)
        {
            var remote = address ?? IPAddress.None;
            lock (entries)
            {
                var now = Environment.TickCount64;
                if (now >= sweepAt)
                {
                    foreach (var pair in entries)
                    {
                        if (now - pair.Value.Start >= WindowMs) entries.Remove(pair.Key);
                    }
                    sweepAt = now + WindowMs;
                }
                if (!entries.TryGetValue(remote, out var window))
                {
                    if (entries.Count >= 1024) return StatusCodes.Status429TooManyRequests;
                    window = (0, now);
                }
                if (now - window.Start >= WindowMs) window = (0, now);
                if (window.Count >= limit) return StatusCodes.Status429TooManyRequests;
                if (expected is not null && FixedTimeEquals(provided, expected))
                {
                    entries.Remove(remote);
                    return StatusCodes.Status200OK;
                }
                entries[remote] = (window.Count + 1, window.Start);
                return expected is null ? StatusCodes.Status200OK : StatusCodes.Status401Unauthorized;
            }
        }
    }

    private static bool FixedTimeEquals(string provided, string expected)
    {
        Span<byte> a = stackalloc byte[SHA256.HashSizeInBytes];
        Span<byte> b = stackalloc byte[SHA256.HashSizeInBytes];
        SHA256.HashData(System.Runtime.InteropServices.MemoryMarshal.AsBytes(provided.AsSpan()), a);
        SHA256.HashData(System.Runtime.InteropServices.MemoryMarshal.AsBytes(expected.AsSpan()), b);
        return CryptographicOperations.FixedTimeEquals(a, b);
    }

    private void OnMerged(string deviceId, string deviceName, EngineResult result)
    {
        if (result.MangaIds.Count > 0 || result.Handoffs.Count > 0)
        {
            _store.RaiseChanged(result.MangaIds, ChangeOrigin.Remote, deviceName.Length > 0 ? deviceName : null, result.Handoffs);
        }
        DeviceSynced?.Invoke(this, new DeviceSyncedEventArgs(
            new SyncDevice(SyncEngine.DeviceKey(deviceId, deviceName), deviceName, SqliteLibraryStore.NowMs(), result.Cursor),
            result.ItemsReceived, result.Sent));
    }

    private static string Header(HttpContext ctx, string name) => ctx.Request.Headers[name].FirstOrDefault() ?? "";

    private async Task<((byte[] Buffer, int Length) Data, ErrorBody? Error)> ReadBody(HttpContext ctx)
    {
        var (raw, overflow) = await ReadUpTo(ctx.Request.Body, _maxBodyBytes + 1).ConfigureAwait(false);
        if (overflow)
        {
            return ((Array.Empty<byte>(), 0), new ErrorBody(413, """{"message":"request body too large"}"""));
        }
        var gzipped = ctx.Request.Headers.ContentEncoding.ToString().Contains("gzip", StringComparison.OrdinalIgnoreCase)
            || (raw.Length >= 2 && raw.Buffer[0] == 0x1f && raw.Buffer[1] == 0x8b);
        if (!gzipped) return (raw, null);
        try
        {
            using var gzip = new System.IO.Compression.GZipStream(new MemoryStream(raw.Buffer, 0, raw.Length, false), System.IO.Compression.CompressionMode.Decompress);
            var (data, inflatedOverflow) = await ReadUpTo(gzip, _maxBodyBytes + 1).ConfigureAwait(false);
            if (inflatedOverflow)
            {
                return ((Array.Empty<byte>(), 0), new ErrorBody(413, """{"message":"request body too large"}"""));
            }
            return (data, null);
        }
        catch (InvalidDataException)
        {
            return ((Array.Empty<byte>(), 0), new ErrorBody(400, """{"message":"body is not a valid backup"}"""));
        }
    }

    private static async Task<((byte[] Buffer, int Length), bool Overflow)> ReadUpTo(Stream stream, long limit)
    {
        var output = new MemoryStream();
        var buffer = new byte[64 * 1024];
        while (true)
        {
            var read = await stream.ReadAsync(buffer).ConfigureAwait(false);
            if (read == 0) break;
            if (output.Length + read > limit) return ((Array.Empty<byte>(), 0), true);
            output.Write(buffer, 0, read);
        }
        return ((output.GetBuffer(), (int)output.Length), false);
    }

    private static BackupMessage DecodeBackup(byte[] buffer, int length) =>
        length == 0 ? new BackupMessage() : BackupMessage.Parser.ParseFrom(new ReadOnlySpan<byte>(buffer, 0, length));

    private static async Task WriteBackup(HttpContext ctx, byte[] data, byte[]? gzData = null)
    {
        if (data.Length > 0 && ctx.Request.Headers.AcceptEncoding.ToString().Contains("gzip", StringComparison.OrdinalIgnoreCase))
        {
            if (gzData != null)
            {
                data = gzData;
            }
            else
            {
                using var compressed = new MemoryStream();
                using (var gzip = new System.IO.Compression.GZipStream(compressed, System.IO.Compression.CompressionLevel.Fastest))
                {
                    gzip.Write(data, 0, data.Length);
                }
                data = compressed.ToArray();
            }
            ctx.Response.Headers.ContentEncoding = "gzip";
        }
        ctx.Response.ContentType = "application/octet-stream";
        ctx.Response.ContentLength = data.Length;
        await ctx.Response.Body.WriteAsync(data).ConfigureAwait(false);
    }

    private static async Task BadRequest(HttpContext ctx, string message)
    {
        ctx.Response.StatusCode = 400;
        ctx.Response.ContentType = "application/json";
        await ctx.Response.WriteAsync(JsonSerializer.Serialize(new { message })).ConfigureAwait(false);
    }

    private static async Task WriteError(HttpContext ctx, ErrorBody error)
    {
        ctx.Response.StatusCode = error.StatusCode;
        ctx.Response.ContentType = "application/json";
        await ctx.Response.WriteAsync(error.Json).ConfigureAwait(false);
    }

    private readonly record struct ErrorBody(int StatusCode, string Json);

    private static bool TryParseCursor(string? value, out long cursor)
    {
        cursor = 0;
        if (string.IsNullOrEmpty(value)) return true;
        if (!long.TryParse(value, out cursor) || cursor < 0) return false;
        return true;
    }

    private static bool TryParseDeletedCategories(string? value, out List<long> uids)
    {
        uids = new List<long>();
        if (string.IsNullOrWhiteSpace(value)) return true;
        foreach (var part in value.Split(','))
        {
            var trimmed = part.Trim();
            if (trimmed.Length == 0) continue;
            if (!long.TryParse(trimmed, out var uid)) return false;
            uids.Add(uid);
        }
        return true;
    }

    private static bool IsValidEvent(string name) =>
        name is "SYNC_STARTED" or "SYNC_SUCCESS" or "SYNC_FAILED" or "SYNC_ERROR" or "SYNC_CANCELLED";

    private static IReadOnlyList<string> LanAddresses(int port, bool localOnly = false)
    {
        var candidates = new List<(string Ip, int Score)>();
        try
        {
            foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (adapter.OperationalStatus != OperationalStatus.Up) continue;
                if (localOnly && (!adapter.SupportsMulticast ||
                    adapter.NetworkInterfaceType is not (NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet))) continue;
                var label = adapter.Name + " " + adapter.Description;
                if (VirtualAdapter.IsMatch(label)) continue;
                var properties = adapter.GetIPProperties();
                var score = 0;
                if (properties.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(System.Net.IPAddress.Any))) score += 100;
                if (adapter.NetworkInterfaceType is NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet) score += 50;
                if (adapter.NetworkInterfaceType == NetworkInterfaceType.Wireless80211) score += 5;
                if (label.Contains("Tailscale", StringComparison.OrdinalIgnoreCase))
                {
                    if (localOnly) continue;
                    score = 10;
                }
                foreach (var address in properties.UnicastAddresses)
                {
                    if (address.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var ip = address.Address.ToString();
                    if (ip == "127.0.0.1" || ip.StartsWith("169.254.")) continue;
                    candidates.Add((ip, score));
                }
            }
        }
        catch (NetworkInformationException)
        {
        }
        return candidates
            .OrderByDescending(c => c.Score)
            .Select(c => c.Ip)
            .Distinct()
            .Select(ip => $"http://{ip}:{port}")
            .ToList();
    }

    private static readonly System.Text.RegularExpressions.Regex VirtualAdapter = new(
        "Hyper-V|vEthernet|VirtualBox|VMware|WSL|Loopback|Bluetooth|Cloudflare|WARP|Npcap|TAP-",
        System.Text.RegularExpressions.RegexOptions.IgnoreCase);

    private sealed record EventBody(string Event, string DeviceId, string DeviceName, string Message);

    public void Dispose()
    {
        StopAsync().GetAwaiter().GetResult();
    }
}
