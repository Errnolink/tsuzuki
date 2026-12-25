using System.Reflection;

namespace Tsuzuki.Core;

public static class DevBuild
{
    public static string? DataRoot { get; } = typeof(DevBuild).Assembly
        .GetCustomAttributes<AssemblyMetadataAttribute>()
        .FirstOrDefault(a => a.Key == "TsuzukiDevData")?.Value is { Length: > 0 } root ? Path.GetFullPath(root) : null;

    public static bool Active => DataRoot is not null;

    public static bool IsPrivate(string root)
    {
        var local = Path.TrimEndingDirectorySeparator(Path.GetFullPath(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData)));
        var full = Path.TrimEndingDirectorySeparator(Path.GetFullPath(root));
        return !full.Equals(local, StringComparison.OrdinalIgnoreCase)
            && !full.StartsWith(local + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }
}
