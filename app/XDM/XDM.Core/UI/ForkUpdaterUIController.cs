using System;
using System.Collections.Generic;
using System.IO;
using System.Threading;
using TraceLog;
using Translations;
using XDM.Core.Downloader;
using XDM.Core.Downloader.Progressive.SingleHttp;
using XDM.Core.Updater;
using XDM.Core.Util;

namespace XDM.Core.UI
{
    /// <summary>
    /// Downloads the build published by this fork's CI and hands it to <see cref="ForkUpdater"/>,
    /// reporting progress on the shared updater dialog.
    /// </summary>
    public class ForkUpdaterUIController
    {
        private readonly IUpdaterUI ui;
        private readonly ForkRelease release;
        private SingleSourceHTTPDownloader? http;

        public ForkUpdaterUIController(IUpdaterUI ui, ForkRelease release)
        {
            this.ui = ui;
            this.release = release;
            this.ui.Cancelled += (_, _) =>
            {
                http?.Stop();
                http = null;
            };
        }

        public void StartUpdate()
        {
            new Thread(() =>
            {
                try
                {
                    ui.Inderminate = false;
                    ui.Label = string.Format(TextResource.GetText("UPD_DOWNLOADING"), release.AssetName);

                    http = new SingleSourceHTTPDownloader(new SingleSourceHTTPDownloadInfo
                    {
                        Uri = release.AssetUrl,
                        File = release.AssetName,
                        Headers = new Dictionary<string, List<string>>
                        {
                            ["User-Agent"] = new() { "XDM-Fork-Updater" }
                        }
                    });
                    http.SetTargetDirectory(Path.GetTempPath());
                    http.Started += ui.DownloadStarted;
                    http.ProgressChanged += OnProgress;
                    http.Cancelled += ui.DownloadCancelled;
                    http.Failed += ui.DownloadFailed;
                    http.Finished += OnFinished;
                    http.Start();
                }
                catch (Exception ex)
                {
                    Log.Debug(ex, "ForkUpdaterUIController.StartUpdate");
                    ui.DownloadFailed(this, new DownloadFailedEventArgs(ErrorCode.Generic));
                }
            })
            { IsBackground = true, Name = "fork-updater" }.Start();
        }

        private void OnProgress(object? sender, ProgressResultEventArgs e)
        {
            try
            {
                ui.DownloadProgressChanged(this, e);
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "ForkUpdaterUIController.OnProgress");
            }
        }

        private void OnFinished(object? sender, EventArgs e)
        {
            var zip = http?.TargetFile;
            try
            {
                if (string.IsNullOrEmpty(zip) || !File.Exists(zip))
                {
                    ui.DownloadFailed(this, new DownloadFailedEventArgs(ErrorCode.Generic));
                    return;
                }

                ui.Inderminate = true;
                ui.Label = TextResource.GetText("UPD_INSTALLING");

                if (!ForkUpdater.InstallAndRestart(zip!, out var error))
                {
                    Log.Debug("Update could not be staged: " + error);
                    ApplicationContext.Application.RunOnUiThread(() =>
                        ApplicationContext.Application.ShowMessageBox(null,
                            string.Format(TextResource.GetText("UPD_INSTALL_FAILED"), error)));
                    ui.DownloadFailed(this, new DownloadFailedEventArgs(ErrorCode.Generic));
                    return;
                }

                // The swap script is waiting for this process to go away before it copies.
                ui.DownloadFinished(sender, e);
                Environment.Exit(0);
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "ForkUpdaterUIController.OnFinished");
                ui.DownloadFailed(this, new DownloadFailedEventArgs(ErrorCode.Generic));
            }
        }
    }
}
