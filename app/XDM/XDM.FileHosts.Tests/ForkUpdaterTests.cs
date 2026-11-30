using System;
using NUnit.Framework;
using XDM.Core.Updater;

namespace XDM.FileHosts.Tests
{
    public class ForkUpdateCheckTests
    {
        private static string Release(string tag, string assetName = "xdm-fork-8.0.25.42-win.zip",
            long size = 6_500_000, string body = "", bool draft = false) => $@"{{
            ""tag_name"": ""{tag}"",
            ""draft"": {draft.ToString().ToLowerInvariant()},
            ""prerelease"": false,
            ""body"": ""{body}"",
            ""assets"": [
                {{ ""name"": ""notes.txt"", ""browser_download_url"": ""https://x.test/notes.txt"", ""size"": 10 }},
                {{ ""name"": ""{assetName}"", ""browser_download_url"": ""https://x.test/{assetName}"", ""size"": {size} }}
            ]
        }}";

        [TestCase("8.0.25.42", "8.0.25.42")]
        [TestCase("v8.0.25.42", "8.0.25.42")]
        [TestCase("release-8.0.26", "8.0.26")]
        [TestCase("8.0", "8.0")]
        [TestCase("v9.1.0.0-beta", "9.1.0.0")]
        public void ReadsVersionsOutOfTags(string tag, string expected)
        {
            Assert.AreEqual(Version.Parse(expected), ForkUpdateCheck.ParseVersion(tag));
        }

        [TestCase("")]
        [TestCase(null)]
        [TestCase("latest")]
        [TestCase("v8")]
        [TestCase("no-digits-here")]
        public void RejectsTagsWithoutAVersion(string? tag)
        {
            Assert.IsNull(ForkUpdateCheck.ParseVersion(tag));
        }

        [Test]
        public void ReadsTheZipAssetOfARelease()
        {
            var release = ForkUpdateCheck.ReadRelease(Release("v8.0.25.42", body: "Erome e correcao do Bunkr"));

            Assert.IsNotNull(release);
            Assert.AreEqual(Version.Parse("8.0.25.42"), release!.Version);
            Assert.AreEqual("v8.0.25.42", release.Tag);
            Assert.AreEqual("xdm-fork-8.0.25.42-win.zip", release.AssetName);
            Assert.AreEqual("https://x.test/xdm-fork-8.0.25.42-win.zip", release.AssetUrl);
            Assert.AreEqual(6_500_000, release.AssetSize);
            Assert.AreEqual("Erome e correcao do Bunkr", release.Notes);
        }

        [Test]
        public void IgnoresReleasesWithNothingToInstall()
        {
            Assert.IsNull(ForkUpdateCheck.ReadRelease(Release("v8.0.25.42", draft: true)), "draft");
            Assert.IsNull(ForkUpdateCheck.ReadRelease(Release("v8.0.25.42", assetName: "xdmsetup.msi")), "sem .zip");
            Assert.IsNull(ForkUpdateCheck.ReadRelease(Release("latest")), "tag sem versão");
            Assert.IsNull(ForkUpdateCheck.ReadRelease(@"{""message"":""Not Found""}"), "sem release");
            Assert.IsNull(ForkUpdateCheck.ReadRelease("<html>503</html>"), "resposta não-JSON");
            Assert.IsNull(ForkUpdateCheck.ReadRelease("[]"), "lista em vez de objeto");
        }

        [Test]
        public void OnlyANewerVersionCounts()
        {
            var release = ForkUpdateCheck.ReadRelease(Release("v8.0.25.42"))!;

            Assert.IsTrue(ForkUpdateCheck.IsNewer(release, Version.Parse("8.0.25.41")));
            Assert.IsTrue(ForkUpdateCheck.IsNewer(release, Version.Parse("8.0.25")), "um build local conta como anterior");
            Assert.IsFalse(ForkUpdateCheck.IsNewer(release, Version.Parse("8.0.25.42")), "mesma versão");
            Assert.IsFalse(ForkUpdateCheck.IsNewer(release, Version.Parse("8.0.26")), "versão local mais nova");
            Assert.IsFalse(ForkUpdateCheck.IsNewer(null, Version.Parse("1.0")));
        }

        [Test]
        public void TheRunningVersionIsReadable()
        {
            var current = ForkUpdateCheck.CurrentVersion();

            Assert.Greater(current.Major, 0, "a versão do app deve sair de AppInfo.APP_VERSION");
        }

        [Test]
        public void NotesAreTrimmedToWholeLines()
        {
            var notes = string.Join("\n", new[] { "linha 1", "", "linha 2", "linha 3", "linha 4" });

            var shortened = ForkUpdateCheck.ShortNotes(notes, maxLines: 2);

            Assert.AreEqual(string.Join(Environment.NewLine, new[] { "linha 1", "linha 2", "…" }), shortened);
            Assert.AreEqual(string.Empty, ForkUpdateCheck.ShortNotes(""));
        }

        [Test]
        public void LongNotesAreCutByLength()
        {
            var shortened = ForkUpdateCheck.ShortNotes(new string('a', 500) + "\n" + new string('b', 500), maxChars: 600);

            StringAssert.EndsWith("…", shortened);
            Assert.Less(shortened.Length, 620);
        }
    }

    public class ForkUpdateScriptTests
    {
        private static string Build() => ForkUpdateScript.Build(
            processId: 4242,
            newVersionDir: @"C:\Temp\xdm-update\new",
            appDir: @"C:\Users\rafae\Documents\My Apps\XDM (beta)",
            backupDir: @"C:\Temp\xdm-update\backup",
            exePath: @"C:\Users\rafae\Documents\My Apps\XDM (beta)\xdm-app.exe",
            logPath: @"C:\Temp\xdm-update\update.log");

        [Test]
        public void WaitsForTheRunningProcessBeforeCopying()
        {
            var script = Build();

            var wait = script.IndexOf("PID eq 4242", StringComparison.Ordinal);
            var copy = script.IndexOf("%NEWDIR%", StringComparison.Ordinal);
            Assert.Greater(wait, 0, "o script precisa esperar o XDM sair");
            Assert.Greater(copy, wait, "a cópia só pode acontecer depois da espera");
        }

        [Test]
        public void BacksUpBeforeOverwritingAndRestoresOnFailure()
        {
            var script = Build();

            var backup = script.IndexOf("robocopy \"%APPDIR%\" \"%BACKUP%\"", StringComparison.Ordinal);
            var overwrite = script.IndexOf("robocopy \"%NEWDIR%\" \"%APPDIR%\"", StringComparison.Ordinal);
            var restore = script.IndexOf("robocopy \"%BACKUP%\" \"%APPDIR%\"", StringComparison.Ordinal);

            Assert.Greater(backup, 0);
            Assert.Greater(overwrite, backup, "o backup vem antes de sobrescrever");
            Assert.Greater(restore, overwrite, "a restauração é o caminho de erro da cópia");
        }

        [Test]
        public void PathsWithSpacesAndParenthesesAreQuoted()
        {
            var script = Build();

            StringAssert.Contains("set \"APPDIR=C:\\Users\\rafae\\Documents\\My Apps\\XDM (beta)\"", script);
            StringAssert.Contains("set \"XDMEXE=C:\\Users\\rafae\\Documents\\My Apps\\XDM (beta)\\xdm-app.exe\"", script);
        }

        [Test]
        public void XdmIsStartedAgainOnBothPaths()
        {
            var script = Build();

            var starts = script.Split(new[] { "start \"\" \"%XDMEXE%\"" }, StringSplitOptions.None).Length - 1;
            Assert.AreEqual(2, starts, "o XDM volta tanto no sucesso quanto na falha");
        }

        [Test]
        public void WaitsBeforeStartingXdmAgain()
        {
            var script = Build();

            // Port 8597 stays held for a moment after the old process ends; starting again at
            // once made the new instance report the port as taken and crash on the warning.
            var pause = $"ping -n {ForkUpdateScript.RestartDelaySeconds + 1} 127.0.0.1 >nul";
            var copy = script.IndexOf("robocopy \"%NEWDIR%\" \"%APPDIR%\"", StringComparison.Ordinal);
            var wait = script.IndexOf(pause, copy, StringComparison.Ordinal);
            var start = script.IndexOf("start \"\" \"%XDMEXE%\"", wait, StringComparison.Ordinal);

            Assert.Greater(wait, copy, "a espera vem depois da cópia");
            Assert.Greater(start, wait, "o XDM só volta depois da espera");
            Assert.AreEqual(2, script.Split(new[] { pause }, StringSplitOptions.None).Length - 1,
                "a espera vale para o caminho de sucesso e o de falha");
        }

        [Test]
        public void GivesUpIfXdmNeverCloses()
        {
            var script = Build();

            StringAssert.Contains($"if %tries% GEQ {ForkUpdateScript.ExitWaitSeconds} (", script);
            StringAssert.Contains("goto fail", script);
        }
    }
}
