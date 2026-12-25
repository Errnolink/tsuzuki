using Microsoft.UI.Xaml;
using Tsuzuki.Presentation.Style;

namespace Tsuzuki.App.Design;

public static class StyleHost
{
    private static readonly string[] Sheets = ["Typography", "Controls", "Popups"];
    private static readonly List<ResourceDictionary> loaded = [];

    public static void Install()
    {
        var resources = Application.Current.Resources;
        var style = Tz.Style;
        Put(resources, "TzSpace", style.Space);
        Put(resources, "TzType", style.Type, Tz.RenderScale);
        Put(resources, "TzIcon", style.Icon);
        Put(resources, "TzSize", style.Size);
        Put(resources, "TzMeasure", style.Measure);
        resources["TzHairlineRadius"] = new CornerRadius(style.Corner.Hairline);
        resources["TzCoverRadiusSmall"] = new CornerRadius(style.Corner.Small);
        resources["TzControlRadius"] = new CornerRadius(style.Corner.Control);
        resources["TzCoverRadius"] = new CornerRadius(style.Corner.Cover);
        resources["TzCardRadius"] = new CornerRadius(style.Corner.Card);
        resources["TzFloatingRadius"] = new CornerRadius(style.Corner.Floating);
        resources["TzPillRadius"] = new CornerRadius(style.Corner.Round);
        resources["OverlayCornerRadius"] = resources["TzCardRadius"];
        foreach (var sheet in loaded)
        {
            resources.MergedDictionaries.Remove(sheet);
        }
        loaded.Clear();
        foreach (var name in Sheets)
        {
            var sheet = new ResourceDictionary { Source = new Uri($"ms-appx:///Design/{name}.xaml") };
            resources.MergedDictionaries.Add(sheet);
            loaded.Add(sheet);
        }
    }

    private static void Put<T>(ResourceDictionary resources, string prefix, T tokens, double scale = 1)
    {
        foreach (var property in typeof(T).GetProperties().Where(p => p.PropertyType == typeof(double)))
        {
            resources[prefix + property.Name] = (double)property.GetValue(tokens)! * scale;
        }
    }
}
