using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class DesignRuleTests
{
    private static string RepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "Tsuzuki.slnx")))
        {
            dir = dir.Parent;
        }
        return dir?.FullName ?? throw new InvalidOperationException("repo root with Tsuzuki.slnx not found above the test assembly");
    }

    [Fact]
    public void App_sources_draw_sizes_radii_and_colours_from_tokens()
    {
        var findings = DesignRules.FindRawTokens(Path.Combine(RepoRoot(), "src", "Tsuzuki.App"));
        Assert.True(findings.Count == 0, string.Join("\n", findings.Select(f => $"{f.File}:{f.Line} {f.Kind}: {f.Text}")));
    }

    [Fact]
    public void The_scanner_flags_a_new_numeric_corner_radius_and_colour()
    {
        var temp = Path.Combine(Path.GetTempPath(), "tsuzuki-design-rules", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(temp);
        File.WriteAllText(Path.Combine(temp, "SomePage.cs"), "var b = new Border { CornerRadius = new CornerRadius(6) };\nvar c = Colors.White;\n");
        var findings = DesignRules.FindRawTokens(temp);
        Directory.Delete(temp, true);
        Assert.Equal(2, findings.Count);
        Assert.Contains(findings, f => f.Kind == "corner radius");
        Assert.Contains(findings, f => f.Kind == "colour literal" && f.Text.Contains("Colors.White"));
    }

    [Theory]
    [InlineData("SomePage.cs", "var b = new Border { Height = 36 };")]
    [InlineData("SomePage.cs", "text.FontSize = 13;")]
    [InlineData("SomePage.cs", "body.Padding = new Thickness(pad, 28, pad, 0);")]
    [InlineData("SomePage.cs", "column.Width = new GridLength(140);")]
    [InlineData("SomePage.xaml", "<Button Padding=\"12,0\" />")]
    public void The_scanner_flags_a_new_size(string file, string line)
    {
        var temp = Directory.CreateTempSubdirectory("tsuzuki-design-rules");
        File.WriteAllText(Path.Combine(temp.FullName, file), line);
        var findings = DesignRules.FindRawTokens(temp.FullName);
        temp.Delete(true);
        Assert.Equal("size literal", Assert.Single(findings).Kind);
    }
}
