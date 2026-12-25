using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace Tsuzuki.Presentation;

public enum ThemeChoice
{
    System,
    Light,
    Dark,
}

public enum ReaderMode
{
    Single,
    Double,
    Webtoon,
}

public enum ReaderFit
{
    Height,
    Width,
    Original,
}

public sealed class AppSettings
{
    public ThemeChoice Theme { get; set; } = ThemeChoice.Dark;
    public ReaderMode ReaderMode { get; set; } = ReaderMode.Single;
    public bool ReaderModeChosen { get; set; }
    public ReaderFit ReaderFit { get; set; } = ReaderFit.Height;
    public bool RightToLeft { get; set; } = true;
    public bool FirstPageAlone { get; set; } = true;
    public bool DataSaver { get; set; }
    public double TileWidth { get; set; } = 168;
    public bool OnboardingDone { get; set; }
    public bool MergeUpdateAnswered { get; set; }
    public bool AutoBackup { get; set; } = true;
    public string? BackupFolder { get; set; }
    public bool BackupDrive { get; set; }
    public bool BackupDriveChosen { get; set; }
    public int AutoBackupKeep { get; set; } = 10;
    public DateTimeOffset LastAutoBackup { get; set; }
    public int LibraryCheckHours { get; set; } = 12;
    public DateTimeOffset LastLibraryCheck { get; set; }
    public string LibrarySort { get; set; } = "recent";
    public long? LibraryCategory { get; set; }
    public long? BrowseSource { get; set; }
    public bool KeepSyncing { get; set; } = true;
    public bool CheckForUpdates { get; set; } = true;
    public bool TrayHintShown { get; set; }
    public bool ReaderHintsShown { get; set; }
    public bool LabMotion { get; set; } = true;
    public bool LabSkeletons { get; set; } = true;
    public bool NextPaneCompact { get; set; }
    public bool LibraryExpanded { get; set; } = true;
    public DetailsHeaderStyle? TitleHeader { get; set; }
    public string LibraryView { get; set; } = "grid";
    public bool LibraryTitles { get; set; }
    public string LibraryFilter { get; set; } = "";
    public string ReaderBackground { get; set; } = "black";
    public int ReaderAutoHideMs { get; set; } = 2400;
    public bool ReaderFilmstrip { get; set; } = true;
    public bool StripSliderLeft { get; set; }
    public int StripWidth { get; set; } = 720;
    public int ReaderWheelScroll { get; set; }
    public string? DownloadsRoot { get; set; }
    public bool DownloadsUnmeteredOnly { get; set; }
    public int? DownloadsDeleteAfterRead { get; set; }
    public List<long> DownloadsAutoCategories { get; set; } = [];
    public List<string>? SourceLanguages { get; set; }
    public bool TrackingUpdateAfterReading { get; set; } = true;
    public bool AutoTrackLinks { get; set; } = false;
    public int WindowX { get; set; }
    public int WindowY { get; set; }
    public int WindowWidth { get; set; }
    public int WindowHeight { get; set; }
    public bool WindowMaximized { get; set; }
    public Dictionary<long, string> PreferredGroups { get; set; } = [];

    [JsonIgnore]
    public string? FilePath { get; private set; }

    public static event Action<Exception>? SaveFailed;

    private JsonObject? defaultsShown;
    private readonly HashSet<string> changedSince = [];

    /// <summary>The saved file could not be read, so what is shown are defaults and only changes made since are written.</summary>
    [JsonIgnore]
    public bool Unreadable => defaultsShown is not null;

    public static AppSettings Load(string path)
    {
        var settings = new AppSettings { FilePath = path };
        try
        {
            if (!File.Exists(path))
            {
                return settings;
            }
            if (Parse(File.ReadAllText(path)) is { } loaded)
            {
                loaded.FilePath = path;
                return loaded;
            }
            KeepDamaged(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            settings.defaultsShown = settings.ToNode();
        }
        return settings;
    }

    public void Save() => TrySave();

    public bool TrySave()
    {
        if (FilePath is null)
        {
            return true;
        }
        var temp = FilePath + ".tmp";
        try
        {
            File.WriteAllText(temp, defaultsShown is null || !File.Exists(FilePath) ? Serialize() : ChangesOver(File.ReadAllText(FilePath)));
            File.Move(temp, FilePath, overwrite: true);
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            SaveFailed?.Invoke(e);
            return false;
        }
    }

    private string ChangesOver(string saved)
    {
        if (Parse(saved) is null)
        {
            KeepDamaged(FilePath!);
            return Serialize();
        }
        var kept = JsonNode.Parse(saved)!.AsObject();
        foreach (var (name, value) in ToNode())
        {
            if (changedSince.Contains(name) || !JsonNode.DeepEquals(value, defaultsShown![name]))
            {
                changedSince.Add(name);
                kept[name] = value?.DeepClone();
            }
        }
        return kept.ToJsonString(SettingsJson.Default.Options);
    }

    private static AppSettings? Parse(string json)
    {
        try
        {
            return JsonSerializer.Deserialize(json, SettingsJson.Default.AppSettings);
        }
        catch (JsonException)
        {
            return null;
        }
    }

    private static void KeepDamaged(string path) =>
        File.Copy(path, Path.ChangeExtension(path, $"damaged-{DateTime.Now:yyyyMMdd-HHmmss}.json"), overwrite: true);

    private string Serialize() => JsonSerializer.Serialize(this, SettingsJson.Default.AppSettings);

    private JsonObject ToNode() => JsonNode.Parse(Serialize())!.AsObject();
}

[JsonSourceGenerationOptions(WriteIndented = true, UseStringEnumConverter = true)]
[JsonSerializable(typeof(AppSettings))]
internal sealed partial class SettingsJson : JsonSerializerContext;
