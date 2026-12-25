using Microsoft.UI.Composition;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Hosting;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Design;

// A soft shadow in the cover's own colour. It sits behind the cover and never tints the page.
public sealed partial class CoverGlow : Grid
{
    private readonly DropShadow shadow;
    private readonly SpriteVisual caster;

    public CoverGlow()
    {
        IsHitTestVisible = false;
        var compositor = ElementCompositionPreview.GetElementVisual(this).Compositor;
        shadow = compositor.CreateDropShadow();
        shadow.BlurRadius = 50;
        shadow.Offset = new(0, 14, 0);
        caster = compositor.CreateSpriteVisual();
        caster.Shadow = shadow;
        ElementCompositionPreview.SetElementChildVisual(this, caster);
        SizeChanged += (_, e) => caster.Size = new((float)e.NewSize.Width, (float)e.NewSize.Height);
    }

    public void Show(CoverTint? tint, bool light)
    {
        shadow.Color = (tint?.Card ?? new Rgb(0, 0, 0)).ToColor();
        shadow.Opacity = tint is null ? 0.3f : light ? 0.5f : 0.75f;
    }
}
