using NUnit.Framework;
using XDM.Core.FileHosts;

namespace XDM.FileHosts.Tests
{
    public class HostSlotsTests
    {
        private static HostSlots NewSlots() => new(new[] { BunkrResolver.HostName });

        [Test]
        public void OnlyOneBunkrDownloadRunsAtATime()
        {
            var slots = NewSlots();
            slots.Register("a", "Bunkr");
            slots.Register("b", "Bunkr");
            slots.Register("c", "Bunkr");

            Assert.IsTrue(slots.TryAcquire("a"));
            Assert.IsFalse(slots.TryAcquire("b"), "o segundo espera");
            Assert.IsFalse(slots.TryAcquire("c"));
            Assert.IsTrue(slots.IsWaitingForHost("b"));
            Assert.IsFalse(slots.IsWaitingForHost("a"), "quem está baixando não está esperando");

            slots.Release("a");

            Assert.IsTrue(slots.TryAcquire("b"), "a vaga passa para o próximo");
            Assert.IsFalse(slots.TryAcquire("c"));
        }

        [Test]
        public void TheSameDownloadKeepsItsSlot()
        {
            var slots = NewSlots();
            slots.Register("a", "Bunkr");

            Assert.IsTrue(slots.TryAcquire("a"));
            Assert.IsTrue(slots.TryAcquire("a"), "retomar o mesmo arquivo não é bloqueado por ele mesmo");
            Assert.IsFalse(slots.IsWaitingForHost("a"));
        }

        [Test]
        public void OtherHostsAreNotLimited()
        {
            var slots = NewSlots();
            slots.Register("g1", "GoFile");
            slots.Register("g2", "GoFile");
            slots.Register("e1", "Erome");

            Assert.IsTrue(slots.TryAcquire("g1"));
            Assert.IsTrue(slots.TryAcquire("g2"), "GoFile continua no limite geral do XDM");
            Assert.IsTrue(slots.TryAcquire("e1"));
            Assert.IsFalse(slots.IsWaitingForHost("g2"));
        }

        [Test]
        public void DownloadsWithoutAKnownHostAreNeverHeld()
        {
            var slots = NewSlots();
            slots.Register("bunkr", "bunkr");
            Assert.IsTrue(slots.TryAcquire("bunkr"), "o nome do host não diferencia maiúsculas");

            Assert.IsTrue(slots.TryAcquire("navegador"), "download comum, sem host de arquivo");
            Assert.IsFalse(slots.IsWaitingForHost("navegador"));
            slots.Register("vazio", null);
            Assert.IsTrue(slots.TryAcquire("vazio"));
        }

        [Test]
        public void ReleasingSomethingThatHoldsNothingIsHarmless()
        {
            var slots = NewSlots();
            slots.Register("a", "Bunkr");
            slots.Register("b", "Bunkr");
            Assert.IsTrue(slots.TryAcquire("a"));

            slots.Release("b");
            slots.Release("desconhecido");

            Assert.IsFalse(slots.TryAcquire("b"), "a vaga continua com quem a tem");
            Assert.AreEqual("Bunkr", slots.HostOf("a"));
            Assert.IsNull(slots.HostOf("nunca-visto"));
        }
    }
}
