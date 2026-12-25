namespace Tsuzuki.Presentation;

public enum ReaderBarPart
{
    PrevChapter,
    Track,
    Position,
    NextChapter,
}

public sealed record ReaderBarRow(ReaderBarPart[] LeftToRight, bool NextOnLeft);

public static class ReaderBarOrder
{
    public static ReaderBarRow For(bool rightToLeft) => rightToLeft
        ? new ReaderBarRow([ReaderBarPart.NextChapter, ReaderBarPart.Track, ReaderBarPart.Position, ReaderBarPart.PrevChapter], NextOnLeft: true)
        : new ReaderBarRow([ReaderBarPart.PrevChapter, ReaderBarPart.Track, ReaderBarPart.Position, ReaderBarPart.NextChapter], NextOnLeft: false);
}
