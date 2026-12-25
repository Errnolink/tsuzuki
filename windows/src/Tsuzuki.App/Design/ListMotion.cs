using Microsoft.UI.Xaml.Media.Animation;

namespace Tsuzuki.App.Design;

public static class ListMotion
{
    public static TransitionCollection ItemTransitions() => new() { new AddDeleteThemeTransition(), new RepositionThemeTransition() };
}
