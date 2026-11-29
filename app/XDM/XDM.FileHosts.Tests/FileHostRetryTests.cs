using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using NUnit.Framework;
using XDM.Core.FileHosts;

namespace XDM.FileHosts.Tests
{
    public class FileHostRetryRecordTests
    {
        [Test]
        public void SurvivesASaveAndLoadRoundTrip()
        {
            var dataDir = Path.Combine(Path.GetTempPath(), "xdm-retry-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(dataDir);
            try
            {
                var record = new FileHostRetryRecord
                {
                    Host = "Bunkr",
                    PageUrl = "https://bunkr.si/f/item-1",
                    SourceUrl = "https://bunkr.si/a/Álbum?page=2",
                    Name = "vídeo (1).mp4",
                    Attempts = 2,
                    LastAttemptUtc = new DateTime(2026, 11, 29, 20, 5, 3, DateTimeKind.Utc)
                };

                FileHostRetry.Save(dataDir, "id1", record);
                var loaded = FileHostRetry.Load(dataDir, "id1");

                Assert.IsNotNull(loaded);
                Assert.AreEqual("Bunkr", loaded!.Host);
                Assert.AreEqual("https://bunkr.si/f/item-1", loaded.PageUrl);
                Assert.AreEqual("https://bunkr.si/a/Álbum?page=2", loaded.SourceUrl);
                Assert.AreEqual("vídeo (1).mp4", loaded.Name);
                Assert.AreEqual(2, loaded.Attempts);
                Assert.AreEqual(record.LastAttemptUtc, loaded.LastAttemptUtc);
                Assert.AreEqual(DateTimeKind.Utc, loaded.LastAttemptUtc.Kind);

                FileHostRetry.Delete(dataDir, "id1");
                Assert.IsNull(FileHostRetry.Load(dataDir, "id1"));
                Assert.IsNull(FileHostRetry.Load(dataDir, "never-saved"));
            }
            finally
            {
                Directory.Delete(dataDir, true);
            }
        }

        [Test]
        public void RecordWithoutAPageIsRejected()
        {
            Assert.IsNull(FileHostRetryRecord.TryParse("host=Bunkr\nname=a.mp4"));
            Assert.IsNull(FileHostRetryRecord.TryParse(string.Empty));
            Assert.IsNotNull(FileHostRetryRecord.TryParse("source=https://x.test/a/1"), "the pasted link is enough");
        }

        [Test]
        public void BrokenLinesAreIgnoredWithoutLosingTheRest()
        {
            var record = FileHostRetryRecord.TryParse("page=https://x.test/f/1\r\nlixo\r\nattempts=abc\r\nlast=nem data\r\nname=a.mp4\r\n");

            Assert.IsNotNull(record);
            Assert.AreEqual("a.mp4", record!.Name);
            Assert.AreEqual(0, record.Attempts);
            Assert.AreEqual(default(DateTime), record.LastAttemptUtc);
        }

        [Test]
        public void PagesAreTriedFilePageFirstAndNeverTwice()
        {
            var both = new FileHostRetryRecord { PageUrl = "https://x.test/f/1", SourceUrl = "https://x.test/a/9" };
            CollectionAssert.AreEqual(new[] { "https://x.test/f/1", "https://x.test/a/9" }, both.Pages().ToList());

            var same = new FileHostRetryRecord { PageUrl = "https://x.test/a/9", SourceUrl = "https://x.test/a/9" };
            CollectionAssert.AreEqual(new[] { "https://x.test/a/9" }, same.Pages().ToList());
        }
    }

    public class FileHostRetryPolicyTests
    {
        private static readonly DateTime Now = new(2026, 11, 29, 21, 0, 0, DateTimeKind.Utc);

        [Test]
        public void WaitsLongerOnEachAttemptAndStopsGrowing()
        {
            var delays = Enumerable.Range(1, FileHostRetry.MaxAttempts).Select(a => FileHostRetry.DelayFor(a)).ToList();

            CollectionAssert.AreEqual(delays.OrderBy(d => d).ToList(), delays, "cada espera é maior que a anterior");
            Assert.AreEqual(TimeSpan.FromSeconds(5), delays.First());
            Assert.AreEqual(TimeSpan.FromMinutes(5), delays.Last());
            Assert.AreEqual(delays.Last(), FileHostRetry.DelayFor(FileHostRetry.MaxAttempts + 7), "não cresce além do limite");
        }

        [Test]
        public void RetriesUpToTheLimitThenGivesUp()
        {
            var record = new FileHostRetryRecord { PageUrl = "https://x.test/f/1", LastAttemptUtc = Now };

            for (var expected = 1; expected <= FileHostRetry.MaxAttempts; expected++)
            {
                Assert.IsTrue(FileHostRetry.ShouldRetry(record, Now), $"tentativa {expected} deveria acontecer");
                Assert.AreEqual(expected, FileHostRetry.RegisterAttempt(record, Now));
            }

            Assert.IsFalse(FileHostRetry.ShouldRetry(record, Now));
        }

        [Test]
        public void AnIdleDownloadGetsItsAttemptsBack()
        {
            var record = new FileHostRetryRecord
            {
                PageUrl = "https://x.test/f/1",
                Attempts = FileHostRetry.MaxAttempts,
                LastAttemptUtc = Now
            };

            Assert.IsFalse(FileHostRetry.ShouldRetry(record, Now + FileHostRetry.AttemptResetAfter));

            var later = Now + FileHostRetry.AttemptResetAfter + TimeSpan.FromMinutes(1);
            Assert.IsTrue(FileHostRetry.ShouldRetry(record, later));
            Assert.AreEqual(1, FileHostRetry.RegisterAttempt(record, later), "conta do zero outra vez");
        }

        [Test]
        public void FindsTheFileAgainByNameOrAsTheOnlyResult()
        {
            var files = new List<ResolvedFile>
            {
                new() { Name = "a.mp4", Url = "https://cdn.test/a?token=1" },
                new() { Name = "b.mp4", Url = "https://cdn.test/b?token=1" }
            };

            Assert.AreEqual("https://cdn.test/b?token=1", FileHostRetry.PickMatch(files, "B.MP4")?.Url);
            Assert.IsNull(FileHostRetry.PickMatch(files, "sumiu.mp4"), "nome que não existe mais");
            Assert.AreEqual("a.mp4", FileHostRetry.PickMatch(files.Take(1).ToList(), "renomeado.mp4")?.Name,
                "página de um arquivo só: é ele, mesmo renomeado");
            Assert.IsNull(FileHostRetry.PickMatch(new List<ResolvedFile>(), "a.mp4"));
        }
    }
}
