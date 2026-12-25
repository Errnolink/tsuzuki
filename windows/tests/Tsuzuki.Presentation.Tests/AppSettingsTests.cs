using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class AppSettingsTests : IDisposable
{
    private readonly DirectoryInfo folder = Directory.CreateTempSubdirectory("tsuzuki-settings");

    private string File_ => Path.Combine(folder.FullName, "settings.json");

    public void Dispose() => folder.Delete(true);

    private AppSettings LoadWhileLocked()
    {
        using var held = new FileStream(File_, FileMode.Open, FileAccess.ReadWrite, FileShare.None);
        return AppSettings.Load(File_);
    }

    private void SaveMine()
    {
        var mine = AppSettings.Load(File_);
        mine.Theme = ThemeChoice.Light;
        mine.TileWidth = 200;
        mine.Save();
    }

    [Fact]
    public void A_background_check_after_a_failed_read_keeps_every_saved_choice()
    {
        SaveMine();
        var settings = LoadWhileLocked();
        settings.LastLibraryCheck = DateTimeOffset.UnixEpoch.AddDays(1);
        settings.Save();

        var kept = AppSettings.Load(File_);
        Assert.Equal((ThemeChoice.Light, 200d), (kept.Theme, kept.TileWidth));
        Assert.Equal(DateTimeOffset.UnixEpoch.AddDays(1), kept.LastLibraryCheck);
    }

    [Fact]
    public void A_choice_made_after_a_failed_read_is_saved_and_can_be_taken_back()
    {
        SaveMine();
        var settings = LoadWhileLocked();
        var before = settings.TileWidth;
        settings.TileWidth = 150;
        settings.Save();
        Assert.Equal((ThemeChoice.Light, 150d), (AppSettings.Load(File_).Theme, AppSettings.Load(File_).TileWidth));
        settings.TileWidth = before;
        settings.Save();
        Assert.Equal((ThemeChoice.Light, before), (AppSettings.Load(File_).Theme, AppSettings.Load(File_).TileWidth));
    }

    [Fact]
    public void A_damaged_file_stays_beside_the_new_one()
    {
        const string damaged = """{ "Theme": "Light", "TileWi""";
        File.WriteAllText(File_, damaged);
        AppSettings.Load(File_).Save();

        var beside = Assert.Single(folder.GetFiles(), f => f.Name != "settings.json");
        Assert.Equal(damaged, File.ReadAllText(beside.FullName));
    }
}
