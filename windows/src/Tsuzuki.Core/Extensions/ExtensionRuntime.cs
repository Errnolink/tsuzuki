using System.IO.Compression;
using System.Security.Cryptography;

namespace Tsuzuki.Core.Extensions;

public sealed record RuntimeProgress(string Step, long Done, long Total);

public sealed class ExtensionRuntime
{
    public const string ServerVersion = "2.4.2539";
    public const string ServerJarUrl = $"https://github.com/Suwayomi/Suwayomi-Server-preview/releases/download/v{ServerVersion}/Suwayomi-Server-v{ServerVersion}.jar";
    public const string ServerJarSha256 = "83a797cfabc97a0b75e0bcc465f39675f167710e24ddda0d031051a15b8672d9";
    public const string JreUrl = "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jre_x64_windows_hotspot_21.0.13_9.zip";
    public const string JreSha256 = "2332c0b4cff6bed722da3567c91d5e47568bcba863fa4945d0a8d6fc76158628";
    public const long DownloadBytes = 49106397L + 178282958L;

    private readonly string root;
    internal string Bundle => Path.Combine(root, $"runtime-{ServerVersion}-{JreSha256[..12]}");
    private string ActiveRoot => Directory.Exists(Bundle) ? Bundle : root;

    public ExtensionRuntime(string root, string hostJar)
    {
        var overrideRoot = Environment.GetEnvironmentVariable("TSUZUKI_EXTENSION_RUNTIME");
        this.root = string.IsNullOrEmpty(overrideRoot) ? root : overrideRoot;
        HostJar = hostJar;
    }

    public string JavaPath => Path.Combine(ActiveRoot, "jre", "bin", "java.exe");
    public string ServerJar => Path.Combine(ActiveRoot, $"suwayomi-server-{ServerVersion}.jar");
    public string HostJar { get; }
    public bool Installed => File.Exists(JavaPath) && File.Exists(ServerJar) && File.Exists(HostJar);

    public async Task InstallAsync(HttpClient http, IProgress<RuntimeProgress>? progress, CancellationToken ct)
    {
        if (Installed)
        {
            RemoveLeftovers();
            return;
        }
        Directory.CreateDirectory(root);
        var staging = Path.Combine(root, "runtime-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(staging);
        try
        {
            var zip = Path.Combine(staging, "jre.zip");
            await DownloadAsync(http, new Uri(JreUrl), zip, JreSha256, "Downloading the Java runtime", progress, ct).ConfigureAwait(false);
            var unpack = Path.Combine(staging, "unpack");
            progress?.Report(new RuntimeProgress("Unpacking the Java runtime", 0, 0));
            await Task.Run(() => ZipFile.ExtractToDirectory(zip, unpack), ct).ConfigureAwait(false);
            var top = Directory.GetDirectories(unpack).Single();
            Directory.Move(top, Path.Combine(staging, "jre"));
            Directory.Delete(unpack, recursive: true);
            File.Delete(zip);
            await DownloadAsync(http, new Uri(ServerJarUrl), Path.Combine(staging, $"suwayomi-server-{ServerVersion}.jar"), ServerJarSha256, "Downloading extension support", progress, ct).ConfigureAwait(false);

            ct.ThrowIfCancellationRequested();
            Publish(staging);
        }
        catch
        {
            if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true);
            throw;
        }
    }

    /// <summary>Puts a complete staging folder in place with one rename, then removes what earlier installs left.</summary>
    internal void Publish(string staging)
    {
        Directory.Move(staging, Bundle);
        RemoveLeftovers();
    }

    /// <summary>
    /// Deletes what earlier installs left: staging folders, and server jars in the root that are not the one in use.
    /// Once a bundle is in use, the Java folder of the layout before bundles goes too. The folder in use stays,
    /// folders that are not ours stay, and so does a leftover that another process is using.
    /// </summary>
    private void RemoveLeftovers()
    {
        foreach (var dir in Directory.EnumerateDirectories(root, "runtime-*"))
        {
            if (Path.GetFileName(dir) != Path.GetFileName(Bundle) && IsStagingName(Path.GetFileName(dir)))
            {
                DeleteIfFree(dir);
            }
        }
        var activeJar = Path.GetFileName(ServerJar);
        foreach (var jar in Directory.EnumerateFiles(root, "suwayomi-server*.jar"))
        {
            if (Path.GetFileName(jar) != activeJar) DeleteIfFree(jar);
        }
        if (Directory.Exists(Bundle))
        {
            DeleteIfFree(Path.Combine(root, "jre"));
        }
    }

    private static bool IsStagingName(string name) =>
        name.Length == "runtime-".Length + 32 && name.AsSpan("runtime-".Length).IndexOfAnyExcept("0123456789abcdef") < 0;

    private static void DeleteIfFree(string path)
    {
        try
        {
            if (Directory.Exists(path)) Directory.Delete(path, recursive: true);
            else File.Delete(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
    }

    private static async Task DownloadAsync(HttpClient http, Uri url, string path, string sha256, string step, IProgress<RuntimeProgress>? progress, CancellationToken ct)
    {
        var temp = path + ".part";
        using (var response = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false))
        {
            response.EnsureSuccessStatusCode();
            var total = response.Content.Headers.ContentLength ?? 0;
            await using var source = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            await using var target = File.Create(temp);
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            var buffer = new byte[1 << 16];
            long done = 0, lastReport = 0;
            int read;
            while ((read = await source.ReadAsync(buffer, ct).ConfigureAwait(false)) > 0)
            {
                hash.AppendData(buffer, 0, read);
                await target.WriteAsync(buffer.AsMemory(0, read), ct).ConfigureAwait(false);
                done += read;
                if (done - lastReport > 1 << 20)
                {
                    lastReport = done;
                    progress?.Report(new RuntimeProgress(step, done, total));
                }
            }
            var actual = Convert.ToHexStringLower(hash.GetHashAndReset());
            if (!actual.Equals(sha256, StringComparison.OrdinalIgnoreCase))
            {
                target.Close();
                File.Delete(temp);
                throw new InvalidDataException($"The download from {url.Host} didn't match its expected checksum.");
            }
        }
        File.Move(temp, path, overwrite: true);
    }
}
