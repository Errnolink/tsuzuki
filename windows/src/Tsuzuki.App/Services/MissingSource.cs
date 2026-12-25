using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core;
using Tsuzuki.Core.Extensions;

namespace Tsuzuki.App;

public static class MissingSource
{
    private const long Local = 0;
    private const long EHentai = 1713178126840476467;
    private const long ExHentai = 6225928719850211219;

    public static bool CanOffer(long sourceId) => sourceId is not (Local or EHentai or ExHentai);

    public static (string Title, string Body) Describe(Engine engine, long sourceId) => sourceId switch
    {
        Local => ("These pages are on another device", "The title was added there from its own files. Your place is kept."),
        EHentai or ExHentai => ($"{Name(engine, sourceId)} can't be read on Windows yet", "Your place is kept."),
        _ => ($"{Name(engine, sourceId)} isn't installed on this PC", "It needs its extension. Your place is kept."),
    };

    public static async Task<bool> OfferAsync(long sourceId)
    {
        if (Services.Engine is not { } engine)
        {
            return false;
        }
        if (engine.Sources.IsReadable(sourceId))
        {
            return true;
        }
        var (title, body) = Describe(engine, sourceId);
        if (!CanOffer(sourceId))
        {
            Toasts.Show(title, body, Icons.Info);
            return false;
        }
        SourceOffer? offer;
        try
        {
            offer = await engine.Extensions.FindSourceAsync(sourceId);
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException)
        {
            Toasts.Show(title, "The extension store couldn't be reached. Check your connection, then try again.", Icons.Info);
            return false;
        }
        if (offer is null)
        {
            var message = engine.Extensions.Stores.Count == 0
                ? "Add the extension store that has it, then open the title again."
                : "None of your extension stores has it. Add the store that does, then open the title again.";
            if (await Dialogs.ConfirmAsync(title, message, "Open Extensions"))
            {
                await App.MainWindow.NavigateRootAsync("extensions");
            }
            return false;
        }
        return await InstallAsync(engine, offer) && engine.Sources.IsReadable(sourceId);
    }

    private static string Name(Engine engine, long sourceId)
    {
        var name = engine.Sources.DisplayName(sourceId);
        return name == sourceId.ToString() ? "This source" : name;
    }

    private static async Task<bool> InstallAsync(Engine engine, SourceOffer offer)
    {
        var extension = offer.Entry.Extension;
        var text = $"Tsuzuki needs this extension to open the title. It comes from the {offer.Entry.Store.Name} store.";
        if (extension.Warning is ContentWarning.Nsfw or ContentWarning.Mixed)
        {
            text += " It can show 18+ titles.";
        }
        if (!engine.Extensions.Runtime.Installed)
        {
            text += $" The first extension also downloads about {ExtensionRuntime.DownloadBytes / 1_000_000} MB of extension support.";
        }
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
        var bar = new ProgressBar { IsIndeterminate = true, Visibility = Visibility.Collapsed };
        var panel = new StackPanel { Spacing = Tz.Space.Medium, MaxWidth = Tz.Measure.Message };
        panel.Children.Add(new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap });
        panel.Children.Add(bar);
        panel.Children.Add(status);
        var dialog = new ContentDialog
        {
            Title = $"Install {extension.Name}?",
            Content = panel,
            PrimaryButtonText = "Install",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        using var stop = new CancellationTokenSource();
        var installed = false;
        dialog.PrimaryButtonClick += (sender, e) =>
        {
            e.Cancel = true;
            _ = Log.Guard("missing-source-install", RunAsync);
        };
        dialog.Closing += (_, _) => stop.Cancel();
        await Dialogs.ShowAsync(dialog);
        return installed;

        async Task RunAsync()
        {
            dialog.IsPrimaryButtonEnabled = false;
            status.Foreground = Theme.Brush("TzTextSecondary");
            status.Text = "Starting\u2026";
            status.Visibility = Visibility.Visible;
            bar.Visibility = Visibility.Visible;
            var progress = new Progress<RuntimeProgress>(p =>
            {
                if (installed || dialog.IsPrimaryButtonEnabled)
                {
                    return;
                }
                bar.IsIndeterminate = p.Total <= 0;
                bar.Value = p.Total > 0 ? p.Done * 100d / p.Total : 0;
                status.Text = p.Step + "\u2026";
            });
            try
            {
                await engine.Extensions.AcceptAsync(offer, progress, stop.Token);
                installed = true;
                dialog.Hide();
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested)
            {
            }
            catch (Exception e) when (e is HttpRequestException or InvalidDataException or NotSupportedException or ExtensionHostException or IOException or TaskCanceledException)
            {
                bar.Visibility = Visibility.Collapsed;
                status.Foreground = Theme.Brush("TzDanger");
                status.Text = e is HttpRequestException ? "The download stopped. Check your connection, then try again." : e.Message;
                dialog.IsPrimaryButtonEnabled = true;
            }
        }
    }
}
