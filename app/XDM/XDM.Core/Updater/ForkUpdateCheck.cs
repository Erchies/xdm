using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace XDM.Core.Updater
{
    /// <summary>
    /// A build published by this fork's CI as a GitHub release.
    /// </summary>
    public class ForkRelease
    {
        public ForkRelease(Version version, string tag, string notes, string assetName, string assetUrl, long assetSize)
        {
            Version = version;
            Tag = tag;
            Notes = notes;
            AssetName = assetName;
            AssetUrl = assetUrl;
            AssetSize = assetSize;
        }

        public Version Version { get; }

        public string Tag { get; }

        /// <summary>What changed, as written in the release body.</summary>
        public string Notes { get; }

        public string AssetName { get; }

        public string AssetUrl { get; }

        public long AssetSize { get; }
    }

    /// <summary>
    /// Reading a release off the GitHub API, kept free of I/O so it can be tested against
    /// recorded answers. The downloading and installing live in <see cref="ForkUpdater"/>.
    /// </summary>
    public static class ForkUpdateCheck
    {
        /// <summary>Only a .zip built for Windows is an update this app can install.</summary>
        public const string AssetExtension = ".zip";

        /// <summary>
        /// Reads the running build's version. The number in <see cref="AppInfo.APP_VERSION"/> is
        /// stamped by the CI as "major.minor.build.run"; a hand built copy keeps the three part
        /// number, which compares lower than any CI build of the same release.
        /// </summary>
        public static Version CurrentVersion()
        {
            return ParseVersion(AppInfo.APP_VERSION) ?? new Version(0, 0);
        }

        /// <summary>
        /// Accepts "8.0.25.42", "v8.0.25.42" and "release-8.0.25.42"; anything without a number
        /// is not a version.
        /// </summary>
        public static Version? ParseVersion(string? text)
        {
            if (string.IsNullOrEmpty(text))
            {
                return null;
            }

            var digits = new StringBuilder();
            var started = false;
            foreach (var c in text!)
            {
                if (char.IsDigit(c))
                {
                    digits.Append(c);
                    started = true;
                }
                else if (c == '.' && started)
                {
                    digits.Append(c);
                }
                else if (started)
                {
                    break;
                }
            }

            var trimmed = digits.ToString().Trim('.');
            if (trimmed.Length == 0 || !trimmed.Contains('.'))
            {
                return null;
            }

            return Version.TryParse(trimmed, out var version) ? version : null;
        }

        /// <summary>
        /// Picks the release out of the GitHub answer, or null when there is nothing installable:
        /// no release yet, a draft, no .zip attached, or an unreadable tag.
        /// </summary>
        public static ForkRelease? ReadRelease(string json)
        {
            JObject payload;
            try
            {
                if (JToken.Parse(json) is not JObject obj)
                {
                    return null;
                }
                payload = obj;
            }
            catch (JsonException)
            {
                return null;
            }

            if ((bool?)payload["draft"] == true)
            {
                return null;
            }

            var version = ParseVersion((string?)payload["tag_name"]);
            if (version == null)
            {
                return null;
            }

            if (payload["assets"] is not JArray assets)
            {
                return null;
            }

            foreach (var asset in assets.OfType<JObject>())
            {
                var name = (string?)asset["name"] ?? string.Empty;
                var url = (string?)asset["browser_download_url"] ?? string.Empty;
                if (!name.EndsWith(AssetExtension, StringComparison.OrdinalIgnoreCase) || url.Length == 0)
                {
                    continue;
                }
                var size = (long?)asset["size"] ?? -1;
                return new ForkRelease(version, (string?)payload["tag_name"] ?? string.Empty,
                    ((string?)payload["body"] ?? string.Empty).Trim(), name, url, size);
            }

            return null;
        }

        /// <summary>
        /// True when <paramref name="release"/> is worth installing over the running build.
        /// </summary>
        public static bool IsNewer(ForkRelease? release, Version current)
        {
            return release != null && release.Version > current;
        }

        /// <summary>
        /// Trims the release notes to what fits in a message box, keeping whole lines.
        /// </summary>
        public static string ShortNotes(string notes, int maxLines = 12, int maxChars = 800)
        {
            var lines = (notes ?? string.Empty)
                .Replace("\r\n", "\n")
                .Split('\n')
                .Select(l => l.TrimEnd())
                .Where(l => l.Length > 0)
                .ToList();

            var kept = new List<string>();
            var total = 0;
            foreach (var line in lines)
            {
                if (kept.Count >= maxLines || total + line.Length > maxChars)
                {
                    kept.Add("…");
                    break;
                }
                kept.Add(line);
                total += line.Length;
            }

            return string.Join(Environment.NewLine, kept);
        }

        /// <summary>
        /// Formats a version the way the release tags are written.
        /// </summary>
        public static string Format(Version version) => version.ToString();

        internal static string Invariant(long value) => value.ToString(CultureInfo.InvariantCulture);
    }
}
