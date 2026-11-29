using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using TraceLog;
using XDM.Core.DataAccess;
using XDM.Core.Downloader;
using XDM.Core.Downloader.Progressive.SingleHttp;
using XDM.Core.FileHosts;
using XDM.Core.IO;

namespace XDM.Core
{
    /// <summary>
    /// Gives a failed GoFile / Bunkr / Erome download a fresh link. Their links are signed and
    /// expire, so resuming with the saved link fails again; the page the file came from is asked
    /// for a new one, the download keeps what it already fetched and carries on.
    /// </summary>
    public static class FileHostRetryService
    {
        /// <summary>
        /// Hosts that take one download at a time. Bunkr asks for it; the others ride on XDM's
        /// usual limit of simultaneous downloads.
        /// </summary>
        public static readonly HostSlots Slots = new(new[] { BunkrResolver.HostName });

        /// <summary>
        /// Host of a download, from this session or from the record left on disk.
        /// </summary>
        public static string? HostOf(string downloadId)
        {
            var host = Slots.HostOf(downloadId);
            if (host == null && FileHostRetry.Load(Config.DataDir, downloadId) is FileHostRetryRecord record
                && record.Host.Length > 0)
            {
                host = record.Host;
                Slots.Register(downloadId, host);
            }
            return host;
        }

        /// <summary>
        /// Remembers the page a download came from, so it can be retried later.
        /// </summary>
        public static void Remember(string downloadId, ResolvedFile file)
        {
            Slots.Register(downloadId, file.Host);
            try
            {
                FileHostRetry.Save(Config.DataDir, downloadId, new FileHostRetryRecord
                {
                    Host = file.Host,
                    PageUrl = string.IsNullOrEmpty(file.PageUrl) ? file.SourceUrl : file.PageUrl,
                    SourceUrl = file.SourceUrl,
                    Name = file.Name
                });
            }
            catch (Exception ex)
            {
                // Only the automatic retry is lost; the download itself is already queued.
                Log.Debug(ex, "Could not save the source page of " + file.Name);
            }
        }

        public static void Forget(string downloadId) => FileHostRetry.Delete(Config.DataDir, downloadId);

        /// <summary>
        /// Moves the record to the download that replaces this one ("Restart"), with the attempts
        /// counted from zero, so the new download can refresh its link too.
        /// </summary>
        public static void Transfer(string oldDownloadId, string? newDownloadId)
        {
            var record = FileHostRetry.Load(Config.DataDir, oldDownloadId);
            if (record != null && !string.IsNullOrEmpty(newDownloadId))
            {
                record.Attempts = 0;
                record.LastAttemptUtc = default;
                try
                {
                    FileHostRetry.Save(Config.DataDir, newDownloadId!, record);
                }
                catch (Exception ex)
                {
                    Log.Debug(ex, "Could not carry the source page over to the restarted download");
                }
            }
            Forget(oldDownloadId);
        }

        /// <summary>
        /// Schedules a retry of a failed download, if it came from a file host and still has
        /// attempts left. Returns false when the download is left stopped, as usual.
        /// </summary>
        public static bool TryScheduleRetry(string downloadId)
        {
            var record = FileHostRetry.Load(Config.DataDir, downloadId);
            if (record == null || !FileHostRetry.ShouldRetry(record, DateTime.UtcNow))
            {
                return false;
            }

            var attempt = FileHostRetry.RegisterAttempt(record, DateTime.UtcNow);
            var delay = FileHostRetry.DelayFor(attempt);
            try
            {
                FileHostRetry.Save(Config.DataDir, downloadId, record);
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "Could not update the retry record");
                return false;
            }

            Log.Debug($"File host download {downloadId} failed, attempt {attempt}/{FileHostRetry.MaxAttempts} in {delay}");
            new Thread(() => RunRetry(downloadId, record, attempt, delay))
            {
                IsBackground = true,
                Name = "filehost-retry"
            }.Start();
            return true;
        }

        private static void RunRetry(string downloadId, FileHostRetryRecord record, int attempt, TimeSpan delay)
        {
            try
            {
                Thread.Sleep(delay);

                // The user may have deleted, restarted or resumed it while we waited.
                var entry = AppDB.Instance.Downloads.GetDownloadById(downloadId);
                if (entry == null || entry is FinishedDownloadItem
                    || FileHostRetry.Load(Config.DataDir, downloadId) == null
                    || ApplicationContext.CoreService.IsDownloadActive(downloadId))
                {
                    return;
                }

                var file = Resolve(record);
                if (file == null)
                {
                    Log.Debug($"No fresh link for {record.Name} (attempt {attempt})");
                    return;
                }

                if (!ApplyNewLink(downloadId, file))
                {
                    return;
                }

                Log.Debug($"Fresh link for {record.Name}, resuming");
                ApplicationContext.Application.RunOnUiThread(() =>
                    ApplicationContext.CoreService.ResumeDownload(
                        new Dictionary<string, DownloadItemBase> { [downloadId] = entry }));
            }
            catch (Exception ex)
            {
                // Runs on its own thread: an escaping exception would take XDM down with it.
                Log.Debug(ex, "File host retry failed");
            }
        }

        /// <summary>
        /// Lists the saved page again and finds the file. The album or folder is tried when the
        /// file page itself is gone.
        /// </summary>
        private static ResolvedFile? Resolve(FileHostRetryRecord record)
        {
            var http = new FileHostWebClient(Config.Instance.Proxy, Config.Instance.NetworkTimeout);
            var options = BuildOptions();
            var context = new FileHostContext();

            foreach (var page in record.Pages())
            {
                try
                {
                    var resolvers = FileHostResolvers.Create(http, options);
                    var resolver = FileHostResolvers.Find(resolvers, page);
                    if (resolver == null)
                    {
                        continue;
                    }
                    var found = resolver.Resolve(new FileHostLink(page, null), context);
                    if (FileHostRetry.PickMatch(found, record.Name) is ResolvedFile match)
                    {
                        return match;
                    }
                }
                catch (FileHostException ex)
                {
                    Log.Debug($"Retry could not list {page}: {ex.Message}");
                }
            }
            return null;
        }

        /// <summary>
        /// Options as the dialog would build them, minus the name filters: the file was already
        /// chosen once, and a filter changed since then should not hide it now.
        /// </summary>
        private static FileHostOptions BuildOptions()
        {
            return new FileHostOptions
            {
                GofileAccountToken = Config.Instance.GofileAccountToken ?? string.Empty,
                GofileWebsiteTokenSalt = Config.Instance.GofileWebsiteTokenSalt ?? string.Empty,
                BunkrCleanName = Config.Instance.BunkrCleanName,
                CreateSubfolders = Config.Instance.FileHostCreateSubfolders,
                Retries = Math.Max(1, Math.Min(Config.Instance.MaxRetry, 5))
            };
        }

        /// <summary>
        /// Points the saved download at the new link, keeping the part already on disk.
        /// </summary>
        private static bool ApplyNewLink(string downloadId, ResolvedFile file)
        {
            var headers = file.Headers.ToDictionary(h => h.Key, h => new List<string>(h.Value));
            try
            {
                // The running download reads the state file; the info file is what a restart uses.
                var state = DownloadStateIO.LoadSingleSourceHTTPDownloaderState(downloadId);
                state.Url = new Uri(file.Url);
                state.Headers = headers;
                // Null means "no cookie header", the same as SetDownloadInfo does.
                state.Cookies = file.Cookies!;
                DownloadStateIO.Save(state);
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "Could not update the download state with the new link");
                return false;
            }

            try
            {
                var info = RequestDataIO.LoadSingleSourceHTTPDownloadInfo(downloadId);
                if (info != null)
                {
                    info.Uri = file.Url;
                    info.Headers = headers;
                    info.Cookies = file.Cookies;
                    RequestDataIO.SaveDownloadInfo(downloadId, info);
                }
            }
            catch (Exception ex)
            {
                // The state above is what the resume uses, so this is not fatal.
                Log.Debug(ex, "Could not update the download info with the new link");
            }
            return true;
        }
    }
}
