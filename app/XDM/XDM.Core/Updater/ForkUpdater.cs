using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using TraceLog;
using XDM.Core.Clients.Http;

namespace XDM.Core.Updater
{
    /// <summary>
    /// Checks this fork's own GitHub releases and installs the build published there.
    ///
    /// The upstream updater only points a browser at a download page, because upstream ships an
    /// installer. This fork publishes a plain zip of the application folder from CI, so the app
    /// can replace itself: see <see cref="ForkUpdateScript"/> for how the swap is done.
    /// </summary>
    public static class ForkUpdater
    {
        private static readonly string UserAgent = "XDM-Fork-Updater";

        public static bool IsSupportedPlatform => Environment.OSVersion.Platform == PlatformID.Win32NT;

        /// <summary>The folder the running build lives in.</summary>
        public static string AppFolder => AppDomain.CurrentDomain.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar);

        /// <summary>
        /// Asks GitHub for the latest release of the fork.
        /// </summary>
        /// <returns>The release, or null when the request failed or nothing is published.</returns>
        public static ForkRelease? FetchLatestRelease()
        {
            try
            {
                using var http = HttpClientFactory.NewHttpClient(Config.Instance.Proxy);
                http.Timeout = TimeSpan.FromSeconds(Math.Max(10, Config.Instance.NetworkTimeout));

                var request = http.CreateGetRequest(new Uri(Links.ForkLatestReleaseGH),
                    new Dictionary<string, List<string>>
                    {
                        ["User-Agent"] = new() { UserAgent },
                        ["Accept"] = new() { "application/vnd.github+json" }
                    });

                using var response = http.Send(request);
                using var stream = response.GetResponseStream();
                using var reader = new StreamReader(stream);
                return ForkUpdateCheck.ReadRelease(reader.ReadToEnd());
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "ForkUpdater.FetchLatestRelease");
                return null;
            }
        }

        /// <summary>
        /// Unpacks the downloaded zip, hands the swap over to a detached script and closes XDM.
        /// Returns false when the update could not be staged, in which case nothing was changed
        /// and the caller should keep running.
        /// </summary>
        public static bool InstallAndRestart(string zipPath, out string error)
        {
            error = string.Empty;
            try
            {
                if (!IsSupportedPlatform)
                {
                    error = "This updater only runs on Windows.";
                    return false;
                }

                var appDir = AppFolder;
                var exePath = Path.Combine(appDir, "xdm-app.exe");
                if (!File.Exists(exePath))
                {
                    error = "xdm-app.exe was not found next to the running build.";
                    return false;
                }

                if (!CanWriteTo(appDir))
                {
                    error = "No permission to write to " + appDir;
                    return false;
                }

                var work = Path.Combine(Path.GetTempPath(), "xdm-update-" + DateTime.Now.ToString("yyyyMMdd-HHmmss"));
                var newDir = Path.Combine(work, "new");
                Directory.CreateDirectory(newDir);

                using (FileStream zipStream = new(zipPath, FileMode.Open))
                using (ZipArchive archive = new(zipStream, ZipArchiveMode.Read))
                {
                    archive.ExtractToDirectory(newDir);
                }

                // CI zips the application folder itself; a zip with everything inside one folder
                // is unwrapped so the files line up with the folder being replaced.
                newDir = UnwrapSingleFolder(newDir);

                if (!File.Exists(Path.Combine(newDir, "xdm-app.exe")))
                {
                    error = "The downloaded file does not look like an XDM build (no xdm-app.exe).";
                    return false;
                }

                var scriptPath = Path.Combine(work, "apply-update.cmd");
                var logPath = Path.Combine(work, "update.log");
                File.WriteAllText(scriptPath, ForkUpdateScript.Build(
                    Process.GetCurrentProcess().Id, newDir, appDir, Path.Combine(work, "backup"), exePath, logPath));

                Log.Debug("Starting update script: " + scriptPath);
                Process.Start(new ProcessStartInfo
                {
                    FileName = "cmd.exe",
                    Arguments = "/c \"" + scriptPath + "\"",
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    WorkingDirectory = work
                });

                return true;
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "ForkUpdater.InstallAndRestart");
                error = ex.Message;
                return false;
            }
        }

        /// <summary>
        /// A zip whose content sits in a single top level folder is stepped into, so that the
        /// files to copy are always at the root of the returned folder.
        /// </summary>
        internal static string UnwrapSingleFolder(string folder)
        {
            if (File.Exists(Path.Combine(folder, "xdm-app.exe")))
            {
                return folder;
            }
            var entries = Directory.GetFileSystemEntries(folder);
            if (entries.Length == 1 && Directory.Exists(entries[0]))
            {
                return entries[0];
            }
            return folder;
        }

        private static bool CanWriteTo(string folder)
        {
            try
            {
                var probe = Path.Combine(folder, ".xdm-update-probe");
                File.WriteAllText(probe, string.Empty);
                File.Delete(probe);
                return true;
            }
            catch (Exception ex)
            {
                Log.Debug(ex, "ForkUpdater.CanWriteTo");
                return false;
            }
        }
    }
}
