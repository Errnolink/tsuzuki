using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Tracking;
using Windows.System;

namespace Tsuzuki.App;

public static class TrackerSignIn
{
    public static async Task SignInAsync(XamlRoot root, ITracker tracker)
    {
        switch (tracker)
        {
            case IBrowserTracker browser:
                await InBrowserAsync(root, browser);
                break;
            case IPasswordTracker password:
                await WithPasswordAsync(root, password);
                break;
        }
        if (!tracker.SignedIn)
        {
            return;
        }
        AppHost.StartAutoTrack(wake: true);
        if (Services.Engine is { } engine)
        {
            _ = Log.Guard("tracking-drain", () => engine.Tracking.DrainAsync());
        }
    }

    private static async Task InBrowserAsync(XamlRoot root, IBrowserTracker tracker)
    {
        if (tracker.Unavailable is { } reason)
        {
            await Dialogs.ShowAsync(new ContentDialog
            {
                Title = "Can't sign in to " + tracker.Name,
                Content = new TextBlock { Text = reason, TextWrapping = TextWrapping.Wrap },
                CloseButtonText = "Close",
                DefaultButton = ContentDialogButton.Close,
                XamlRoot = root,
            });
            return;
        }
        var waiting = new ProgressBar { IsIndeterminate = true };
        var error = new TextBlock { TextWrapping = TextWrapping.Wrap, Foreground = Theme.Brush("TzDanger"), Visibility = Visibility.Collapsed };
        var panel = new StackPanel { Spacing = Tz.Space.Small, MinWidth = Tz.Measure.Panel };
        panel.Children.Add(new TextBlock { Text = "Your browser opens " + tracker.Name + ". Allow Tsuzuki there and you come back here by yourself.", TextWrapping = TextWrapping.Wrap });
        panel.Children.Add(waiting);
        panel.Children.Add(new TextBlock { Text = "Tsuzuki never sees your password. It keeps the sign-in in Windows Credential Manager on this PC; it is never synced.", TextWrapping = TextWrapping.Wrap, Style = (Style)Application.Current.Resources["TzCaption"] });
        panel.Children.Add(error);
        var dialog = new ContentDialog
        {
            Title = "Sign in to " + tracker.Name,
            Content = panel,
            PrimaryButtonText = "Open browser again",
            SecondaryButtonText = tracker.NeedsNewSignIn ? "Use another account" : string.Empty,
            CloseButtonText = "Cancel",
            XamlRoot = root,
        };
        using var cancel = new CancellationTokenSource();
        Uri? page = null;
        var running = false;

        void Say(string text)
        {
            error.Text = text;
            error.Visibility = Visibility.Visible;
        }

        async Task RunAsync()
        {
            running = true;
            waiting.Visibility = Visibility.Visible;
            error.Visibility = Visibility.Collapsed;
            try
            {
                AppLinks.Claim();
                await Services.TrackerDesk.SignInAsync(tracker, async start => await Launcher.LaunchUriAsync(page = start), cancel.Token);
                dialog.Hide();
                Toasts.Show("Signed in to " + tracker.Name, null, Icons.Check, seconds: 3);
            }
            catch (OperationCanceledException) when (cancel.IsCancellationRequested)
            {
            }
            catch (Exception failure)
            {
                Log.Error("tracker-sign-in", failure);
                Say(failure is TrackerSignInException or SiteBusyException
                    ? failure.Message
                    : "Tsuzuki couldn't finish the sign-in to " + tracker.Name + ". Check your connection and try again.");
                waiting.Visibility = Visibility.Collapsed;
            }
            finally
            {
                running = false;
            }
        }

        void OnWrongReply(object? sender, EventArgs e) => dialog.DispatcherQueue.TryEnqueue(() =>
            Say("An answer arrived that doesn't belong to this sign-in. Tsuzuki ignored it and is still waiting."));

        dialog.PrimaryButtonClick += (sender, e) =>
        {
            e.Cancel = true;
            _ = Log.Guard("tracker-sign-in", async () =>
            {
                if (!running)
                {
                    await RunAsync();
                }
                else if (page is not null)
                {
                    await Launcher.LaunchUriAsync(page);
                }
            });
        };
        dialog.SecondaryButtonClick += (_, e) =>
        {
            e.Cancel = true;
            tracker.Logout();
            dialog.SecondaryButtonText = string.Empty;
        };
        Services.TrackerDesk.WrongReply += OnWrongReply;
        dialog.Opened += (_, _) => _ = RunAsync();
        try
        {
            await Dialogs.ShowAsync(dialog);
        }
        finally
        {
            Services.TrackerDesk.WrongReply -= OnWrongReply;
            cancel.Cancel();
        }
    }

    private static async Task WithPasswordAsync(XamlRoot root, IPasswordTracker tracker)
    {
        var user = new TextBox { Header = tracker.Id == TrackerIds.Kitsu ? "Email" : "Username" };
        var password = new PasswordBox { Header = "Password" };
        var error = new TextBlock { TextWrapping = TextWrapping.Wrap, Foreground = Theme.Brush("TzDanger"), Visibility = Visibility.Collapsed };
        var panel = new StackPanel { Spacing = Tz.Space.Small, MinWidth = Tz.Measure.Panel };
        panel.Children.Add(user);
        panel.Children.Add(password);
        panel.Children.Add(new TextBlock { Text = "Your password goes only to " + tracker.Name + ". Tsuzuki keeps the sign-in token in Windows Credential Manager on this PC; it is never synced.", TextWrapping = TextWrapping.Wrap, Style = (Style)Application.Current.Resources["TzCaption"] });
        panel.Children.Add(error);
        var dialog = new ContentDialog
        {
            Title = "Sign in to " + tracker.Name,
            Content = panel,
            PrimaryButtonText = "Sign in",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = root,
        };
        dialog.PrimaryButtonClick += async (_, e) =>
        {
            var deferral = e.GetDeferral();
            try
            {
                await tracker.LoginAsync(user.Text.Trim(), password.Password);
            }
            catch (Exception failure) when (failure is HttpRequestException or TrackerSignInException or System.Text.Json.JsonException)
            {
                error.Text = failure.Message;
                error.Visibility = Visibility.Visible;
                e.Cancel = true;
            }
            finally
            {
                deferral.Complete();
            }
        };
        await Dialogs.ShowAsync(dialog);
    }
}
