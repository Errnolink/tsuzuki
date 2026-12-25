using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class SettingsLayoutTests
{
    private static readonly SettingId[] BeforeOneColumn =
    [
        SettingId.Theme, SettingId.DetailsHeader,
        SettingId.CoverSize,
        SettingId.Extensions,
        SettingId.TrackerAccounts, SettingId.LinkMangaDexTitles, SettingId.PhoneTrackers, SettingId.UpdateProgress,
        SettingId.DownloadFolder, SettingId.UnmeteredOnly, SettingId.DeleteAfterReading, SettingId.AutoDownload,
        SettingId.PageLayout, SettingId.ReadingDirection, SettingId.CoverPageAlone, SettingId.DataSaver, SettingId.ReaderShortcuts,
        SettingId.PairPhone, SettingId.KeepSyncing, SettingId.StartWithWindows,
        SettingId.BackupFolder, SettingId.BackUpNow, SettingId.BackupDrive, SettingId.DailyBackup, SettingId.BackupsToKeep, SettingId.RestoreBackup,
        SettingId.CheckForUpdates, SettingId.UpdateNow, SettingId.AppVersion, SettingId.DataFolder, SettingId.MangaDexNotice, SettingId.IconNotice,
    ];

    [Fact]
    public void Every_setting_from_before_the_one_column_page_is_still_on_it()
    {
        var shown = SettingsLayout.Groups.SelectMany(g => g.Settings).ToHashSet();
        Assert.Empty(BeforeOneColumn.Except(shown));
    }

    [Fact]
    public void Every_setting_is_placed_exactly_once()
    {
        var shown = SettingsLayout.Groups.SelectMany(g => g.Settings).Order();
        Assert.Equal(Enum.GetValues<SettingId>(), shown);
    }

    [Fact]
    public void Lab_choices_saved_by_an_older_version_still_apply()
    {
        var folder = Directory.CreateTempSubdirectory("tsuzuki-settings");
        try
        {
            var path = Path.Combine(folder.FullName, "settings.json");
            File.WriteAllText(path, """{ "LabMotion": false, "LabSkeletons": false }""");
            AppSettings.Load(path).Save();
            var kept = AppSettings.Load(path);
            Assert.False(kept.LabMotion);
            Assert.False(kept.LabSkeletons);
        }
        finally
        {
            folder.Delete(true);
        }
    }
}
