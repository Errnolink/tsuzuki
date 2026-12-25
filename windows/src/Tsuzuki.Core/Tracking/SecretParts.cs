using System.Globalization;
using System.Security.Cryptography;

namespace Tsuzuki.Core.Tracking;

public static class SecretParts
{
    public const int Longest = 1000;
    private const string Mark = "tsuzuki-part";

    public static IReadOnlyList<string> Split(string secret)
    {
        if (secret.Length <= Longest)
        {
            return [secret];
        }
        var set = Convert.ToHexString(RandomNumberGenerator.GetBytes(8));
        var pieces = secret.Chunk(Longest).ToList();
        return [.. pieces.Select((piece, i) => string.Create(CultureInfo.InvariantCulture, $"{Mark}|{set}|{pieces.Count}|{i}|{new string(piece)}"))];
    }

    public static string? Join(Func<int, string?> part)
    {
        if (part(0) is not { } first)
        {
            return null;
        }
        if (Read(first) is not { } head)
        {
            return first;
        }
        var pieces = new List<string> { head.Text };
        for (var i = 1; i < head.Count; i++)
        {
            if (part(i) is not { } text || Read(text) is not { } next || next.Set != head.Set || next.Index != i)
            {
                return null;
            }
            pieces.Add(next.Text);
        }
        return string.Concat(pieces);
    }

    private static (string Set, int Count, int Index, string Text)? Read(string text)
    {
        var fields = text.Split('|', 5);
        return fields.Length == 5 && fields[0] == Mark
            && int.TryParse(fields[2], CultureInfo.InvariantCulture, out var count)
            && int.TryParse(fields[3], CultureInfo.InvariantCulture, out var index)
            ? (fields[1], count, index, fields[4])
            : null;
    }
}
