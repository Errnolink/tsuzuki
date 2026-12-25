using Tsuzuki.Core.Reader;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class TitleNumberMovesTests : IDisposable
{
    private readonly DirectoryInfo folder = Directory.CreateTempSubdirectory("tsuzuki-moves");
    private static readonly ReaderProfile Manga = new(ReaderLayout.Double, true, PageFit.Width, true, 1.5);
    private static readonly ReaderProfile Strip = new(ReaderLayout.Strip, false, PageFit.Screen, false);

    private string Settings => Path.Combine(folder.FullName, "settings.json");
    private string Profiles => Path.Combine(folder.FullName, "reader-profiles.json");

    public void Dispose() => folder.Delete(true);

    private TitleNumberMoves Started() => new(AppSettings.Load(Settings), ReaderProfiles.Load(Profiles));

    private void Saved(params (long Id, ReaderProfile Profile, string Group)[] titles)
    {
        var settings = AppSettings.Load(Settings);
        var profiles = ReaderProfiles.Load(Profiles);
        foreach (var (id, profile, group) in titles)
        {
            settings.PreferredGroups[id] = group;
            profiles.Set(id, profile);
        }
        settings.Save();
        profiles.Save();
    }

    private (ReaderProfile? Profile, string? Group) On(long id) =>
        (ReaderProfiles.Load(Profiles).Get(id), AppSettings.Load(Settings).PreferredGroups.GetValueOrDefault(id));

    [Fact]
    public void A_converted_title_keeps_its_reading_direction_and_group_also_when_the_start_is_cut_off()
    {
        Saved((7, Manga, "Team A"), (3, Strip, "Team B"), (4, Strip, "Team C"));
        Started().Move(7, 3);
        Started().Move(7, 3);
        Assert.Equal((Manga, "Team A"), On(3));
        Started().Forget(7);
        Started().Forget(7);
        Assert.Equal((Manga, "Team A"), On(3));
        Assert.Equal((null, null), On(7));
        Assert.Equal((Strip, "Team C"), On(4));
    }

    [Fact]
    public void A_title_that_followed_the_defaults_still_does()
    {
        Saved((3, Strip, "Team B"));
        Started().Move(7, 3);
        Started().Move(7, 3);
        Assert.Equal((null, null), On(3));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void A_file_that_can_not_be_read_leaves_the_move_for_later(bool settings)
    {
        Saved((7, Manga, "Team A"));
        TitleNumberMoves moves;
        using (new FileStream(settings ? Settings : Profiles, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) moves = Started();
        Assert.Throws<IOException>(() => moves.Move(7, 3));
        Assert.Equal((Manga, "Team A"), On(7));
    }
}
