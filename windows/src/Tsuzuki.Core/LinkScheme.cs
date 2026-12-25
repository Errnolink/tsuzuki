using System.Text.RegularExpressions;

namespace Tsuzuki.Core;

public static partial class LinkScheme
{
    public const string Name = "tsuzuki";

    public static string Command(string exe) => $"\"{exe}\" \"%1\"";

    public static bool MayClaim(string? registered, string exe, bool testBuild, Func<string, bool> exists) =>
        !testBuild || Executable(registered) is not { } owner || IsOwner(registered, exe) || !exists(owner);

    public static bool IsOwner(string? registered, string exe) =>
        Executable(registered) is { } owner && owner.Equals(exe, StringComparison.OrdinalIgnoreCase);

    public static string? Find(string commandLine) =>
        Link().Match(commandLine) is { Success: true } link ? link.Value : null;

    public static bool IsLink(string argument) => argument.StartsWith(Name + ":", StringComparison.OrdinalIgnoreCase);

    private static string? Executable(string? command)
    {
        var text = command?.Trim();
        if (string.IsNullOrEmpty(text))
        {
            return null;
        }
        if (text[0] == '"')
        {
            var end = text.IndexOf('"', 1);
            return end > 1 ? text[1..end] : null;
        }
        return text.Split(' ')[0];
    }

    [GeneratedRegex(@"(?<![\w.+-])tsuzuki:[^\s""]+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Link();
}
