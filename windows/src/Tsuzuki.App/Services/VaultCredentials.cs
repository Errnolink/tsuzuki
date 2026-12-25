using Tsuzuki.Core.Tracking;
using Windows.Security.Credentials;

namespace Tsuzuki.App;

public sealed class VaultCredentials : ITrackerCredentials
{
    private static readonly string Resource = Tsuzuki.Core.AppIdentity.DataFolder + " tracker";
    private readonly PasswordVault? vault = Tsuzuki.Core.DevBuild.Active ? null : new();
    private readonly Dictionary<int, string?> cache = [];

    public string? Read(int trackerId)
    {
        lock (cache)
        {
            if (cache.TryGetValue(trackerId, out var known))
            {
                return known;
            }
            if (vault is null)
            {
                return null;
            }
            var secret = SecretParts.Join(part => Kept(vault, Entry(trackerId, part)));
            cache[trackerId] = secret;
            return secret;
        }
    }

    public void Write(int trackerId, string? secret)
    {
        lock (cache)
        {
            if (vault is null)
            {
                cache[trackerId] = secret;
                return;
            }
            cache.Remove(trackerId);
            for (var part = 0; Kept(vault, Entry(trackerId, part)) is not null; part++)
            {
                vault.Remove(vault.Retrieve(Resource, Entry(trackerId, part)));
            }
            var parts = secret is null ? [] : SecretParts.Split(secret);
            for (var part = 0; part < parts.Count; part++)
            {
                vault.Add(new PasswordCredential(Resource, Entry(trackerId, part), parts[part]));
            }
            cache[trackerId] = secret;
        }
    }

    private static string Entry(int trackerId, int part) => part == 0 ? trackerId.ToString() : trackerId + "." + part;

    private static string? Kept(PasswordVault vault, string entry)
    {
        try
        {
            var credential = vault.Retrieve(Resource, entry);
            credential.RetrievePassword();
            return credential.Password;
        }
        catch (Exception)
        {
            return null;
        }
    }
}
