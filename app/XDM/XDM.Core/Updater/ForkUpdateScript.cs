using System;
using System.Globalization;
using System.Text;

namespace XDM.Core.Updater
{
    /// <summary>
    /// Builds the batch file that swaps the application folder once XDM has closed.
    ///
    /// Windows will not let a running program overwrite its own files, so the new build is
    /// written by a separate process: it waits for this one to exit, keeps a copy of the old
    /// folder, copies the new files over it, and starts XDM again. If the copy fails it puts
    /// the old folder back, so a failed update never leaves a half written install.
    /// </summary>
    public static class ForkUpdateScript
    {
        /// <summary>Seconds the script waits for XDM to close before giving up.</summary>
        public const int ExitWaitSeconds = 60;

        /// <summary>
        /// Pause between the old process going away and the new one starting. XDM listens on
        /// port 8597 for the browser extension, and Windows holds that socket for a moment
        /// after the process ends; starting again too early makes the new instance report the
        /// port as taken.
        /// </summary>
        public const int RestartDelaySeconds = 5;

        public static string Build(int processId, string newVersionDir, string appDir, string backupDir, string exePath, string logPath)
        {
            var pid = processId.ToString(CultureInfo.InvariantCulture);
            var script = new StringBuilder();

            script.AppendLine("@echo off");
            script.AppendLine("setlocal");
            script.AppendLine(Set("LOG", logPath));
            script.AppendLine(Set("NEWDIR", newVersionDir));
            script.AppendLine(Set("APPDIR", appDir));
            script.AppendLine(Set("BACKUP", backupDir));
            script.AppendLine(Set("XDMEXE", exePath));
            script.AppendLine("echo [%date% %time%] XDM update started>\"%LOG%\"");
            script.AppendLine();

            script.AppendLine("rem --- wait for XDM to close ---");
            script.AppendLine("set /a tries=0");
            script.AppendLine(":wait");
            script.AppendLine($"tasklist /FI \"PID eq {pid}\" 2>nul | find \"{pid}\" >nul");
            script.AppendLine("if errorlevel 1 goto closed");
            script.AppendLine("set /a tries+=1");
            script.AppendLine($"if %tries% GEQ {ExitWaitSeconds} (");
            script.AppendLine("  echo XDM did not close, update aborted>>\"%LOG%\"");
            script.AppendLine("  goto fail");
            script.AppendLine(")");
            script.AppendLine("ping -n 2 127.0.0.1 >nul");
            script.AppendLine("goto wait");
            script.AppendLine();

            script.AppendLine(":closed");
            script.AppendLine("rem --- keep a copy of the current build ---");
            script.AppendLine("robocopy \"%APPDIR%\" \"%BACKUP%\" /E /R:1 /W:1 /NFL /NDL /NJH /NJS>>\"%LOG%\"");
            script.AppendLine("if errorlevel 8 (");
            script.AppendLine("  echo could not back up the current build, update aborted>>\"%LOG%\"");
            script.AppendLine("  goto fail");
            script.AppendLine(")");
            script.AppendLine();

            script.AppendLine("rem --- copy the new build over it ---");
            script.AppendLine("robocopy \"%NEWDIR%\" \"%APPDIR%\" /E /IS /IT /R:2 /W:1 /NFL /NDL /NJH /NJS>>\"%LOG%\"");
            script.AppendLine("if errorlevel 8 (");
            script.AppendLine("  echo copy failed, putting the previous build back>>\"%LOG%\"");
            script.AppendLine("  robocopy \"%BACKUP%\" \"%APPDIR%\" /E /IS /IT /R:1 /W:1 /NFL /NDL /NJH /NJS>>\"%LOG%\"");
            script.AppendLine("  goto fail");
            script.AppendLine(")");
            script.AppendLine();

            script.AppendLine("echo [%date% %time%] update finished>>\"%LOG%\"");
            script.AppendLine(WaitBeforeRestart());
            script.AppendLine("start \"\" \"%XDMEXE%\"");
            script.AppendLine("exit /b 0");
            script.AppendLine();

            script.AppendLine(":fail");
            script.AppendLine("echo [%date% %time%] update failed>>\"%LOG%\"");
            script.AppendLine(WaitBeforeRestart());
            script.AppendLine("start \"\" \"%XDMEXE%\"");
            script.AppendLine("exit /b 1");

            return script.ToString();
        }

        /// <summary>
        /// ping is used as the sleep that every Windows install has.
        /// </summary>
        private static string WaitBeforeRestart() =>
            $"ping -n {RestartDelaySeconds + 1} 127.0.0.1 >nul";

        /// <summary>
        /// A quoted `set` that survives paths with spaces, ampersands and parentheses.
        /// </summary>
        private static string Set(string name, string value) => $"set \"{name}={value}\"";
    }
}
