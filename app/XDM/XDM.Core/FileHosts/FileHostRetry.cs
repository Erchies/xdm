using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;

namespace XDM.Core.FileHosts
{
    /// <summary>
    /// What is needed to ask the host for a file again. GoFile and Bunkr hand out signed links
    /// that stop working after a while, so the link saved with the download is useless on a
    /// retry: only the page it came from can produce a fresh one.
    /// </summary>
    public class FileHostRetryRecord
    {
        public string Host { get; set; } = string.Empty;

        /// <summary>
        /// Most specific page that lists this file again: the file page on Bunkr, the album or
        /// folder elsewhere.
        /// </summary>
        public string PageUrl { get; set; } = string.Empty;

        /// <summary>
        /// Link the user pasted. Kept for reference and used when <see cref="PageUrl"/> fails.
        /// </summary>
        public string SourceUrl { get; set; } = string.Empty;

        /// <summary>
        /// File name as it was added, used to find the file again in a listing.
        /// </summary>
        public string Name { get; set; } = string.Empty;

        public int Attempts { get; set; }

        public DateTime LastAttemptUtc { get; set; }

        /// <summary>
        /// Pages to try, in order, without repeating.
        /// </summary>
        public IEnumerable<string> Pages()
        {
            if (PageUrl.Length > 0)
            {
                yield return PageUrl;
            }
            if (SourceUrl.Length > 0 && !string.Equals(SourceUrl, PageUrl, StringComparison.OrdinalIgnoreCase))
            {
                yield return SourceUrl;
            }
        }

        public string Format()
        {
            var lines = new[]
            {
                "host=" + Clean(Host),
                "page=" + Clean(PageUrl),
                "source=" + Clean(SourceUrl),
                "name=" + Clean(Name),
                "attempts=" + Attempts.ToString(CultureInfo.InvariantCulture),
                "last=" + DateTime.SpecifyKind(LastAttemptUtc, DateTimeKind.Utc).ToString("o", CultureInfo.InvariantCulture)
            };
            return string.Join(Environment.NewLine, lines) + Environment.NewLine;
        }

        /// <summary>
        /// Reads a record back. Unknown or broken lines are ignored; a record without a page to
        /// ask again is rejected.
        /// </summary>
        public static FileHostRetryRecord? TryParse(string? text)
        {
            var record = new FileHostRetryRecord();
            foreach (var rawLine in (text ?? string.Empty).Split('\n'))
            {
                var line = rawLine.TrimEnd('\r');
                var separator = line.IndexOf('=');
                if (separator <= 0)
                {
                    continue;
                }
                var value = line.Substring(separator + 1);
                switch (line.Substring(0, separator))
                {
                    case "host": record.Host = value; break;
                    case "page": record.PageUrl = value; break;
                    case "source": record.SourceUrl = value; break;
                    case "name": record.Name = value; break;
                    case "attempts":
                        record.Attempts = int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out var n) ? n : 0;
                        break;
                    case "last":
                        record.LastAttemptUtc = DateTime.TryParse(value, CultureInfo.InvariantCulture,
                            DateTimeStyles.RoundtripKind, out var date) ? date.ToUniversalTime() : default;
                        break;
                }
            }
            return record.Pages().Any() ? record : null;
        }

        private static string Clean(string? value) =>
            (value ?? string.Empty).Replace('\r', ' ').Replace('\n', ' ');
    }

    /// <summary>
    /// Stores, per download, the page its link came from, so a failed download can be given a
    /// fresh link instead of retrying one that has expired.
    /// </summary>
    public static class FileHostRetry
    {
        public const string Extension = ".filehost";

        /// <summary>
        /// Automatic attempts before leaving the download stopped for good.
        /// </summary>
        public const int MaxAttempts = 5;

        /// <summary>
        /// A download idle for this long starts counting attempts from zero, so retrying it by
        /// hand days later still gets the automatic attempts.
        /// </summary>
        public static readonly TimeSpan AttemptResetAfter = TimeSpan.FromHours(1);

        private static readonly int[] DelaySeconds = { 5, 15, 45, 120, 300 };

        public static string PathFor(string dataDir, string downloadId) => Path.Combine(dataDir, downloadId + Extension);

        public static void Save(string dataDir, string downloadId, FileHostRetryRecord record)
        {
            File.WriteAllText(PathFor(dataDir, downloadId), record.Format(), new UTF8Encoding(true));
        }

        /// <summary>
        /// The record of a download, or null when there is none or it cannot be read.
        /// </summary>
        public static FileHostRetryRecord? Load(string dataDir, string downloadId)
        {
            try
            {
                var path = PathFor(dataDir, downloadId);
                return File.Exists(path) ? FileHostRetryRecord.TryParse(File.ReadAllText(path)) : null;
            }
            catch (Exception ex) when (ex is IOException || ex is UnauthorizedAccessException || ex is ArgumentException)
            {
                return null;
            }
        }

        public static void Delete(string dataDir, string downloadId)
        {
            try
            {
                File.Delete(PathFor(dataDir, downloadId));
            }
            catch (Exception ex) when (ex is IOException || ex is UnauthorizedAccessException || ex is ArgumentException)
            {
                // The record is only a hint for the next retry; leaving it behind is harmless.
            }
        }

        /// <summary>
        /// How long to wait before attempt number <paramref name="attempt"/> (1 based).
        /// </summary>
        public static TimeSpan DelayFor(int attempt)
        {
            var index = Math.Max(1, Math.Min(attempt, DelaySeconds.Length)) - 1;
            return TimeSpan.FromSeconds(DelaySeconds[index]);
        }

        /// <summary>
        /// Attempts already spent, counting from zero again once the download has been idle.
        /// </summary>
        public static int AttemptsSoFar(FileHostRetryRecord record, DateTime nowUtc)
        {
            return nowUtc - record.LastAttemptUtc > AttemptResetAfter ? 0 : record.Attempts;
        }

        public static bool ShouldRetry(FileHostRetryRecord record, DateTime nowUtc)
        {
            return record.Pages().Any() && AttemptsSoFar(record, nowUtc) < MaxAttempts;
        }

        /// <summary>
        /// Records that an attempt is being made now and returns its number.
        /// </summary>
        public static int RegisterAttempt(FileHostRetryRecord record, DateTime nowUtc)
        {
            record.Attempts = AttemptsSoFar(record, nowUtc) + 1;
            record.LastAttemptUtc = nowUtc;
            return record.Attempts;
        }

        /// <summary>
        /// Finds the wanted file in a fresh listing: by name, or the single result when a file
        /// page was listed. A name that no longer exists returns null.
        /// </summary>
        public static ResolvedFile? PickMatch(IList<ResolvedFile> files, string name)
        {
            if (files == null || files.Count == 0)
            {
                return null;
            }
            var match = files.FirstOrDefault(f => string.Equals(f.Name, name, StringComparison.OrdinalIgnoreCase));
            return match ?? (files.Count == 1 ? files[0] : null);
        }
    }
}
