using Tsuzuki.Core.Images;
using Xunit;

namespace Tsuzuki.Core.Tests;

// The headers are the first bytes of 300x450 pictures written by ffmpeg (libwebp, libaom).
public sealed class ImageHeaderTests
{
    private const string WebpExtended = "UklGRrQBAABXRUJQVlA4WAoAAAAQAAAAKwEAwQEA";
    private const string WebpLossless = "UklGRioAAABXRUJQVlA4TB4AAAAvK0FwAAcQ9Y/+BxSkbcDMv/zbiP6n8B//8R//7Qw=";
    private const string AvifUpToPictureData =
        "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAAD5bWV0YQAAAAAAAAAvaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAFBpY3R1cmVIYW5kbGVy" +
        "AAAAAA5waXRtAAAAAAABAAAAHmlsb2MAAAAARAAAAQABAAAAAQAAASEAAAAsAAAAKGlpbmYAAAAAAAEAAAAaaW5mZQIAAAAAAQAAYXYwMUNvbG9yAAAAAGpp" +
        "cHJwAAAAS2lwY28AAAAUaXNwZQAAAAAAAAEsAAABwgAAABBwaXhpAAAAAAMICAgAAAAMYXYxQ4EADAAAAAATY29scm5jbHgAAgACAAIAAAAAF2lwbWEAAAAA" +
        "AAAAAQABBAECgwQAAAA0";

    [Fact]
    public void An_extended_webp_reports_its_canvas()
    {
        Assert.Equal((300, 450), ImageHeader.Parse(Convert.FromBase64String(WebpExtended)));
    }

    [Fact]
    public void An_extended_webp_uses_all_24_bits_of_each_side()
    {
        var data = Convert.FromBase64String(WebpExtended);
        ReadOnlySpan<byte> sides = [0x56, 0x34, 0x12, 0xBC, 0x9A, 0x78];
        sides.CopyTo(data.AsSpan(24));

        Assert.Equal((0x123457, 0x789ABD), ImageHeader.Parse(data));
    }

    [Fact]
    public void A_lossless_webp_reports_its_size()
    {
        Assert.Equal((300, 450), ImageHeader.Parse(Convert.FromBase64String(WebpLossless)));
    }

    [Fact]
    public void An_avif_reports_its_size_when_the_picture_data_runs_past_what_was_read()
    {
        byte[] data = [.. Convert.FromBase64String(AvifUpToPictureData), .. "mdat"u8, 0x0A, 0x07];

        Assert.Equal((300, 450), ImageHeader.Parse(data));
    }

    [Fact]
    public void An_avif_size_box_without_room_for_the_height_gives_nothing()
    {
        byte[] data =
        [
            0, 0, 0, 12, .. "ftypavif"u8,
            0, 0, 0, 44, .. "meta"u8, 0, 0, 0, 0,
            0, 0, 0, 32, .. "iprp"u8,
            0, 0, 0, 24, .. "ipco"u8,
            0, 0, 0, 16, .. "ispe"u8, 0, 0, 0, 0, 0, 0, 1, 0x2C,
        ];

        Assert.Null(ImageHeader.Parse(data));
    }
}
