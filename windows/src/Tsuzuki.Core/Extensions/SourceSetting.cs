using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Extensions;

public enum SourceSettingKind
{
    Toggle,
    Select,
    Multi,
    Text,
}

public sealed record SourceSetting(string Key, string Label, string Summary, SourceSettingKind Kind, IReadOnlyList<FilterOption> Options, IReadOnlyList<string> Chosen);
