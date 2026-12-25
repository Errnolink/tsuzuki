namespace Tsuzuki.Core.Sources;

public static class SourceLanguages
{
    public static IReadOnlyList<string> Default(string systemLanguage) =>
        [.. new[] { "en", "all", systemLanguage }.Distinct(StringComparer.OrdinalIgnoreCase)];

    /// <summary>
    /// The sources worth listing for the chosen languages. A source that offers none of them
    /// is listed in full, so an installed extension never disappears.
    /// </summary>
    public static IReadOnlyList<ISource> Visible(IReadOnlyList<ISource> sources, IReadOnlyCollection<string> languages)
    {
        bool Chosen(ISource source) => languages.Any(l => Matches(source.Lang, l));
        var offered = sources.Where(Chosen).Select(s => s.Name).ToHashSet(StringComparer.Ordinal);
        return [.. sources.Where(s => Chosen(s) || !offered.Contains(s.Name))];
    }

    private static bool Matches(string source, string chosen) =>
        source.Equals(chosen, StringComparison.OrdinalIgnoreCase)
        || (source.Length > chosen.Length && source[chosen.Length] == '-' && source.StartsWith(chosen, StringComparison.OrdinalIgnoreCase));
}
