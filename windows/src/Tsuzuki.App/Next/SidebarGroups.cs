using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Next;

public sealed partial class NavPane
{
    internal readonly Button Back = ToolButton.Create(Icons.ArrowLeft, "Back");
    internal readonly Border SearchHost = new() { Margin = new Thickness(Tz.Space.Small, 0, Tz.Space.Small, Tz.Space.Medium) };
    internal readonly Button SearchButton = ToolButton.Create(Icons.Search, "Search (Ctrl+F)");
    private readonly Button toggle = ToolButton.Create(Icons.PanelLeftOpen, "Expand sidebar");
    private readonly Button fold = ToolButton.Create(Icons.PanelLeftClose, "Collapse sidebar");
    private readonly Button categoryToggle = ToolButton.Create(Icons.ChevronDown, "Show categories");
    private readonly Button categoryEdit = ToolButton.Create(Icons.More, "Edit categories");
    private readonly Border shortcut = new()
    {
        Child = new TextBlock
        {
            Text = "Ctrl K",
            FontSize = Tz.Type.Caption,
            Foreground = ShellTheme.Brush("TzTextSecondary"),
            TextLineBounds = TextLineBounds.Tight,
        },
        Padding = new Thickness(Tz.Space.Compact, Tz.Space.XSmall, Tz.Space.Compact, Tz.Space.XSmall),
        Margin = new Thickness(0, 0, Tz.Space.Small, 0),
        BorderThickness = new Thickness(Tz.Space.Hairline),
        BorderBrush = ShellTheme.Brush("TzStrokeStrong"),
        CornerRadius = Design.Tz.Radius("TzCoverRadiusSmall"),
        VerticalAlignment = VerticalAlignment.Center,
    };
    private readonly StackPanel categoryList = new();
    private readonly TextBlock brand = ShellTheme.Text("Tsuzuki", "TzBodyStrong");
    private readonly List<(long? Uid, Button Button)> categoryButtons = [];
    private IReadOnlyList<SidebarCategory> categories = Sidebar.Categories([], false);
    internal event EventHandler? ToggleRequested;
    internal event EventHandler? CommandsRequested;
    internal event EventHandler<long?>? CategoryRequested;

    private StackPanel BuildHeader()
    {
        var line = new Grid { Height = Tz.Size.TitleBar, Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.XSmall, 0) };
        Back.HorizontalAlignment = toggle.HorizontalAlignment = SearchButton.HorizontalAlignment = HorizontalAlignment.Left;
        toggle.Margin = SearchButton.Margin = new Thickness(Tz.Space.Compact, 0, 0, 0);
        fold.HorizontalAlignment = HorizontalAlignment.Right;
        brand.Margin = new Thickness(Tz.Size.NavIcon, 0, Tz.Size.NavIcon, 0);
        brand.VerticalAlignment = VerticalAlignment.Center;
        line.Children.Add(Back);
        line.Children.Add(brand);
        line.Children.Add(fold);
        fold.Click += (_, _) => ToggleRequested?.Invoke(this, EventArgs.Empty);
        toggle.Click += (_, _) => ToggleRequested?.Invoke(this, EventArgs.Empty);
        return new StackPanel { Children = { line, toggle, SearchHost, SearchButton } };
    }

    private Button BuildCommands()
    {
        var commands = MakeItem("commands", Icons.Command, "Commands").Button;
        commands.Click -= OnItemClick;
        commands.Click += (_, _) => CommandsRequested?.Invoke(this, EventArgs.Empty);
        Grid.SetColumn(shortcut, 2);
        ((Grid)commands.Content).Children.Add(shortcut);
        AutomationProperties.SetAcceleratorKey(commands, "Ctrl+K");
        return commands;
    }

    private void BuildLibrary()
    {
        var library = MakeItem("library", Icons.Library, "Library");
        var actions = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 0, Tz.Space.Small, 0), Children = { categoryEdit, categoryToggle } };
        categoryToggle.Click += (_, _) =>
        {
            Services.Settings.LibraryExpanded = !Services.Settings.LibraryExpanded;
            Services.Settings.Save();
            ApplyGroups();
            ApplySelection(false);
        };
        categoryEdit.Click += (_, _) => EditMenu().ShowAt(categoryEdit);
        top.Children.Add(new Grid { Children = { library.Button, actions } });
        top.Children.Add(categoryList);
    }

    private void ApplyGroups()
    {
        var full = Sidebar.ShowLabel(compact) ? Visibility.Visible : Visibility.Collapsed;
        brand.Visibility = fold.Visibility = shortcut.Visibility = SearchHost.Visibility = categoryToggle.Visibility = categoryEdit.Visibility = chevron.Visibility = full;
        toggle.Visibility = SearchButton.Visibility = compact ? Visibility.Visible : Visibility.Collapsed;
        sources.Visibility = items["extensions"].Button.Visibility = Sidebar.InlineSources(compact, sourcesOpen) ? Visibility.Visible : Visibility.Collapsed;
        categoryList.Visibility = Sidebar.InlineCategories(compact, Services.Settings.LibraryExpanded) ? Visibility.Visible : Visibility.Collapsed;
        ((FontIcon)categoryToggle.Content).Glyph = Services.Settings.LibraryExpanded ? Icons.ChevronUp : Icons.ChevronDown;
        var label = Services.Settings.LibraryExpanded ? "Hide categories" : "Show categories";
        AutomationProperties.SetName(categoryToggle, label);
        ToolTipService.SetToolTip(categoryToggle, label);
    }

    internal void SetCategories(IReadOnlyList<CategoryInfo> list, bool uncategorized)
    {
        var rows = Sidebar.Categories(list, uncategorized);
        if (rows.SequenceEqual(categories) && categoryButtons.Count > 0) return;
        categories = rows;
        categoryList.Children.Clear();
        categoryButtons.Clear();
        foreach (var category in categories)
        {
            var glyph = ShellTheme.Glyph(category.Uid is null ? Icons.Grid : Icons.Tag, Tz.Icon.Medium);
            var button = ItemButton(ItemRow(glyph, category.Name, child: true, out _), category.Name);
            ToolTipService.SetToolTip(button, category.Name);
            button.Click += (_, _) => CategoryRequested?.Invoke(this, category.Uid);
            categoryButtons.Add((category.Uid, button));
            categoryList.Children.Add(button);
        }
        ApplySelection(false);
    }

    private void OpenCategories()
    {
        var menu = new MenuFlyout();
        foreach (var category in categories)
        {
            var item = new ToggleMenuFlyoutItem { Text = category.Name, IsChecked = category.Uid == Services.Settings.LibraryCategory };
            item.Click += (_, _) => CategoryRequested?.Invoke(this, category.Uid);
            menu.Items.Add(item);
        }
        menu.Items.Add(new MenuFlyoutSeparator());
        var edit = new MenuFlyoutSubItem { Text = "Edit categories" };
        AddEditors(edit.Items);
        menu.Items.Add(edit);
        menu.ShowAt(items["library"].Button);
    }

    private MenuFlyout EditMenu()
    {
        var menu = new MenuFlyout();
        AddEditors(menu.Items);
        return menu;
    }

    private void AddEditors(IList<MenuFlyoutItemBase> menu)
    {
        var create = new MenuFlyoutItem { Text = "New category…" };
        create.Click += (_, _) => _ = Log.Guard("create category", () => EditAsync(null));
        menu.Add(create);
        foreach (var category in categories.Where(c => c.Uid is > 0))
        {
            var rename = new MenuFlyoutItem { Text = $"Rename {category.Name}…" };
            rename.Click += (_, _) => _ = Log.Guard("rename category", () => EditAsync(category));
            menu.Add(rename);
        }
    }

    private static async Task EditAsync(SidebarCategory? category)
    {
        if (Services.Engine is not { } engine) return;
        var text = await Dialogs.PromptAsync(category is null ? "New category" : $"Rename {category.Name}", "Name", category is null ? "Create" : "Rename");
        if (string.IsNullOrWhiteSpace(text)) return;
        if (category?.Uid is long uid) await engine.Library.RenameCategoryAsync(uid, text.Trim());
        else await engine.Library.CreateCategoryAsync(text.Trim());
    }
}
