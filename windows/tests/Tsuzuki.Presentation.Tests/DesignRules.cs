using System.Text.RegularExpressions;

namespace Tsuzuki.Presentation.Tests;

public static class DesignRules
{
    public sealed record RawToken(string File, int Line, string Kind, string Text);

    public sealed record Allowance(string File, string Reason);

    public static readonly Allowance[] Allowances =
    [
        new("MainWindow.xaml.cs", "title bar system button colours and minimum window size"),
        new("DevicesPage.cs", "QR frame stays white for scan contrast"),
    ];

    private static readonly Regex CornerCSharp = new(@"new CornerRadius\(\s*[1-9]", RegexOptions.Compiled);
    private static readonly Regex CornerXaml = new(@"CornerRadius=""\s*[1-9]", RegexOptions.Compiled);
    private static readonly Regex FromArgb = new(@"Color\.FromArgb\(\s*\d+\s*,\s*\d+\s*,\s*\d+\s*,\s*\d+\s*\)", RegexOptions.Compiled);
    private static readonly Regex NamedColor = new(@"(?<![A-Za-z0-9])Colors\.[A-Z][A-Za-z]+", RegexOptions.Compiled);
    private static readonly Regex HexColor = new(@"#[0-9A-Fa-f]{8}\b|#[0-9A-Fa-f]{6}\b", RegexOptions.Compiled);

    private static readonly Regex SizeCSharp = new(@"\b(?:Min|Max)?(?:Width|Height)\s*=\s*-?[1-9][\d.]*\s*[,;})]|\b(?:FontSize|LineHeight|(?:Column|Row|Horizontal|Vertical)?Spacing)\s*=\s*-?[1-9]|new Thickness\((?:[^()]*,)?\s*-?[1-9][\d.]*\s*[,)]|new GridLength\(\s*[1-9][\d.]*\s*\)", RegexOptions.Compiled);
    private static readonly Regex SizeXaml = new(@"\b(?:(?:Min|Max)?(?:Width|Height)|FontSize|LineHeight|(?:Column|Row)?Spacing|Margin|Padding)=""[-\d.,]*[1-9][\d.,]*""", RegexOptions.Compiled);

    public static List<RawToken> FindRawTokens(string sourceRoot)
    {
        var found = new List<RawToken>();
        foreach (var file in Directory.EnumerateFiles(sourceRoot, "*.*", SearchOption.AllDirectories))
        {
            var normalised = file.Replace('\\', '/');
            if (normalised.Contains("/bin/") || normalised.Contains("/obj/") || normalised.Contains("/Dev/"))
            {
                continue;
            }
            if (!normalised.EndsWith(".cs", StringComparison.OrdinalIgnoreCase) && !normalised.EndsWith(".xaml", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            var relative = Path.GetRelativePath(sourceRoot, file).Replace('\\', '/');
            var inDesign = relative.Equals("Design", StringComparison.OrdinalIgnoreCase)
                || relative.StartsWith("Design/", StringComparison.OrdinalIgnoreCase)
                || relative.Contains("/Design/", StringComparison.OrdinalIgnoreCase);
            var allowed = Allowances.Any(a => relative.EndsWith(a.File, StringComparison.OrdinalIgnoreCase));
            var lines = File.ReadAllLines(file);
            for (var i = 0; i < lines.Length; i++)
            {
                var line = lines[i];
                if (allowed)
                {
                    continue;
                }
                if (CornerCSharp.IsMatch(line))
                {
                    found.Add(new RawToken(relative, i + 1, "corner radius", line.Trim()));
                }
                if (CornerXaml.IsMatch(line))
                {
                    found.Add(new RawToken(relative, i + 1, "corner radius", line.Trim()));
                }
                if (inDesign)
                {
                    continue;
                }
                if ((normalised.EndsWith(".cs", StringComparison.OrdinalIgnoreCase) ? SizeCSharp : SizeXaml).IsMatch(line))
                {
                    found.Add(new RawToken(relative, i + 1, "size literal", line.Trim()));
                }
                if (FromArgb.IsMatch(line))
                {
                    found.Add(new RawToken(relative, i + 1, "colour literal", line.Trim()));
                }
                foreach (Match match in NamedColor.Matches(line))
                {
                    if (match.Value != "Colors.Transparent")
                    {
                        found.Add(new RawToken(relative, i + 1, "colour literal", line.Trim()));
                        break;
                    }
                }
                foreach (Match match in HexColor.Matches(line))
                {
                    if (match.Value != "#00000000")
                    {
                        found.Add(new RawToken(relative, i + 1, "colour literal", line.Trim()));
                        break;
                    }
                }
            }
        }
        return found;
    }
}
