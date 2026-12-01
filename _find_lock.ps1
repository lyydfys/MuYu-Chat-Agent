$ErrorActionPreference = 'Stop'
$target = 'E:\MAC\feature\chat\build\intermediates\compile_r_class_jar\debug\generateDebugRFile\R.jar'

$src = @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

public static class RmLock {
    [StructLayout(LayoutKind.Sequential)]
    struct RM_UNIQUE_PROCESS {
        public int dwProcessId;
        public System.Runtime.InteropServices.ComTypes.FILETIME ProcessStartTime;
    }

    const int CCH_RM_MAX_APP_NAME = 255;
    const int CCH_RM_MAX_SVC_NAME = 63;

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct RM_PROCESS_INFO {
        public RM_UNIQUE_PROCESS Process;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = CCH_RM_MAX_APP_NAME + 1)]
        public string strAppName;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = CCH_RM_MAX_SVC_NAME + 1)]
        public string strServiceShortName;
        public int ApplicationType;
        public uint AppStatus;
        public uint TSSessionId;
        [MarshalAs(UnmanagedType.Bool)]
        public bool bRestartable;
    }

    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    static extern int RmStartSession(out uint pSessionHandle, int dwSessionFlags, string strSessionKey);
    [DllImport("rstrtmgr.dll")]
    static extern int RmEndSession(uint pSessionHandle);
    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    static extern int RmRegisterResources(uint pSessionHandle, uint nFiles, string[] rgsFilenames,
        uint nApplications, IntPtr rgApplications, uint nServices, string[] rgsServiceNames);
    [DllImport("rstrtmgr.dll")]
    static extern int RmGetList(uint dwSessionHandle, out uint pnProcInfoNeeded,
        ref uint pnProcInfo, [In, Out] RM_PROCESS_INFO[] rgAffectedApps, ref uint lpdwRebootReasons);

    public static List<string> Who(string path) {
        var result = new List<string>();
        uint session = 0;
        string key = Guid.NewGuid().ToString();
        int rc = RmStartSession(out session, 0, key);
        if (rc != 0) { result.Add("RmStartSession failed rc=" + rc); return result; }
        try {
            rc = RmRegisterResources(session, 1, new string[] { path }, 0, IntPtr.Zero, 0, null);
            if (rc != 0) { result.Add("RmRegisterResources failed rc=" + rc); return result; }
            uint needed = 0, count = 0, reasons = 0;
            rc = RmGetList(session, out needed, ref count, null, ref reasons);
            if (rc == 234 && needed > 0) {
                count = needed;
                var arr = new RM_PROCESS_INFO[count];
                rc = RmGetList(session, out needed, ref count, arr, ref reasons);
                if (rc == 0) {
                    for (int i = 0; i < count; i++) {
                        result.Add(arr[i].Process.dwProcessId + "|" + arr[i].strAppName);
                    }
                } else { result.Add("RmGetList#2 failed rc=" + rc); }
            } else if (rc == 0) {
                result.Add("NONE");
            } else { result.Add("RmGetList failed rc=" + rc); }
        } finally { RmEndSession(session); }
        return result;
    }
}
'@

Add-Type -TypeDefinition $src -Language CSharp

if (-not (Test-Path $target)) { Write-Output 'R.jar absent'; exit 0 }
Write-Output "querying lockers for R.jar"
$lockers = [RmLock]::Who($target)
foreach ($l in $lockers) {
    Write-Output "LOCKER: $l"
    if ($l -match '^(\d+)\|') {
        $pid_ = [int]$Matches[1]
        $pr = Get-Process -Id $pid_ -ErrorAction SilentlyContinue
        if ($pr) {
            $cl = (Get-CimInstance Win32_Process -Filter "ProcessId=$pid_" -ErrorAction SilentlyContinue).CommandLine
            Write-Output ("    start={0} cpu={1}s" -f $pr.StartTime.ToString('HH:mm:ss'), [math]::Round($pr.CPU,1))
            $role = if ($cl -match 'GradleDaemon') { 'GRADLE_DAEMON' } elseif ($cl -match 'kotlin-daemon') { 'KOTLIN_DAEMON' } else { 'OTHER' }
            Write-Output "    role=$role"
        }
    }
}
