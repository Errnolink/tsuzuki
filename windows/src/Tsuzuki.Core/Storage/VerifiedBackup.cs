using System.IO.Compression;
using System.Security.Cryptography;
using Tsuzuki.Core.Merging.Graph;

namespace Tsuzuki.Core.Storage;

public sealed class VerifiedBackup
{
    private readonly Dictionary<OriginKey, LegacyMessage> records;

    private VerifiedBackup(string name, string digest, Dictionary<OriginKey, LegacyMessage> records)
    {
        Name = name;
        Digest = digest;
        this.records = records;
    }

    public string Name { get; }
    public string Digest { get; }

    public static async Task<VerifiedBackup> ReadAsync(string path, CancellationToken ct = default)
    {
        var packed = await File.ReadAllBytesAsync(path, ct).ConfigureAwait(false);
        using var bytes = new MemoryStream();
        using (var zip = new GZipStream(new MemoryStream(packed), CompressionMode.Decompress))
        {
            await zip.CopyToAsync(bytes, ct).ConfigureAwait(false);
        }
        var backup = LegacyMessage.Read(MessageShape.Backup, bytes.ToArray());
        var records = backup.Messages("backupManga").GroupBy(OriginKey.Of).Where(group => group.Count() == 1).ToDictionary(group => group.Key, group => group.Single());
        return new VerifiedBackup(Path.GetFileName(path), Convert.ToHexString(SHA256.HashData(packed)), records);
    }

    internal bool Holds(OriginKey key) => records.ContainsKey(key);

    internal bool Holds(IEnumerable<LegacyMessage> stored) =>
        stored.All(record => records.TryGetValue(OriginKey.Of(record), out var kept) && kept.SameAs(record));
}
