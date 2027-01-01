param(
    [Parameter(Mandatory)][string]$NodeScript,
    [string]$ArgumentsJson = '[]',
    [ValidateRange(10,1800)][int]$TimeoutSeconds = 300
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'An interactive Windows session is required.' }
$root = Split-Path $PSScriptRoot -Parent
$script = (Resolve-Path -LiteralPath $NodeScript).Path
$scriptsRoot = [IO.Path]::GetFullPath($PSScriptRoot) + [IO.Path]::DirectorySeparatorChar
if (!$script.StartsWith($scriptsRoot,[StringComparison]::OrdinalIgnoreCase) -or
    [IO.Path]::GetExtension($script) -ne '.cjs' -or
    !(Get-Content -LiteralPath $script -Raw).Contains('const MICA_BACKGROUND_TEST = true;')) {
    throw 'Only explicitly opted-in, isolated-profile Node acceptance scripts are supported.'
}
$parsed = ConvertFrom-Json -InputObject $ArgumentsJson -NoEnumerate
if ($parsed -isnot [Array] -or @($parsed | Where-Object { $_ -isnot [string] }).Count) {
    throw 'ArgumentsJson must be a JSON array of strings.'
}
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$logs = Join-Path ([IO.Path]::GetTempPath()) ('mica-test-desktop-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $logs

Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
public static class MicaTestDesktop {
    public static int PeakWindows { get; private set; }
    delegate bool EnumWindow(IntPtr window, IntPtr parameter);
    [DllImport("user32.dll",SetLastError=true)] static extern bool EnumDesktopWindows(IntPtr desktop,EnumWindow callback,IntPtr parameter);
    [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)] struct STARTUPINFO {
        public int cb; public string reserved, desktop, title;
        public int x,y,width,height,xChars,yChars,fill,flags;
        public short show,reservedSize; public IntPtr reservedBytes,input,output,error;
    }
    [StructLayout(LayoutKind.Sequential)] struct PROCESS_INFORMATION { public IntPtr process,thread; public uint pid,tid; }
    [StructLayout(LayoutKind.Sequential)] struct SECURITY_ATTRIBUTES { public int length; public IntPtr descriptor; [MarshalAs(UnmanagedType.Bool)] public bool inherit; }
    [StructLayout(LayoutKind.Sequential)] struct BASIC_LIMITS {
        public long processTime,jobTime; public uint flags; public UIntPtr minWorking,maxWorking;
        public uint activeProcesses; public UIntPtr affinity; public uint priority,scheduling;
    }
    [StructLayout(LayoutKind.Sequential)] struct IO_COUNTERS { public ulong readOps,writeOps,otherOps,readBytes,writeBytes,otherBytes; }
    [StructLayout(LayoutKind.Sequential)] struct EXTENDED_LIMITS {
        public BASIC_LIMITS basic; public IO_COUNTERS io; public UIntPtr processMemory,jobMemory,peakProcess,peakJob;
    }
    [DllImport("user32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateDesktopW(string name,IntPtr device,IntPtr mode,uint flags,uint access,IntPtr security);
    [DllImport("user32.dll",SetLastError=true)] static extern bool CloseDesktop(IntPtr desktop);
    [DllImport("user32.dll",SetLastError=true)] static extern IntPtr OpenInputDesktop(uint flags,bool inherit,uint access);
    [DllImport("user32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool GetUserObjectInformationW(IntPtr handle,int index,StringBuilder info,int length,out int needed);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool CreateProcessW(string app,StringBuilder args,IntPtr processSecurity,IntPtr threadSecurity,bool inherit,uint flags,IntPtr environment,string cwd,ref STARTUPINFO startup,out PROCESS_INFORMATION process);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateFileW(string file,uint access,uint share,ref SECURITY_ATTRIBUTES security,uint creation,uint flags,IntPtr template);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateJobObjectW(IntPtr security,string name);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool SetInformationJobObject(IntPtr job,int type,ref EXTENDED_LIMITS value,uint length);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool TerminateProcess(IntPtr process,uint code);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint WaitForSingleObject(IntPtr handle,uint milliseconds);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool GetExitCodeProcess(IntPtr process,out uint code);
    static void Check(bool result) { if(!result) throw new Win32Exception(Marshal.GetLastWin32Error()); }
    static string Quote(string value) {
        var text = new StringBuilder("\""); int slashes=0;
        foreach(char c in value) {
            if(c=='\\') { slashes++; continue; }
            if(c=='\"') { text.Append('\\',slashes*2+1); text.Append(c); }
            else { text.Append('\\',slashes); text.Append(c); }
            slashes=0;
        }
        text.Append('\\',slashes*2); return text.Append('"').ToString();
    }
    public static string InputDesktop() {
        IntPtr handle=OpenInputDesktop(0,false,1);
        if(handle==IntPtr.Zero) throw new Win32Exception(Marshal.GetLastWin32Error());
        try { int needed; var name=new StringBuilder(512); Check(GetUserObjectInformationW(handle,2,name,name.Capacity*2,out needed)); return name.ToString(); }
        finally { CloseDesktop(handle); }
    }
    public static int Run(string name,string node,string[] args,string cwd,string stdout,string stderr,int timeout) {
        IntPtr desktop=IntPtr.Zero,job=IntPtr.Zero,output=IntPtr.Zero,error=IntPtr.Zero,input=IntPtr.Zero;
        var process=new PROCESS_INFORMATION(); bool assigned=false;
        try {
            desktop=CreateDesktopW(name,IntPtr.Zero,IntPtr.Zero,0,0x1ff,IntPtr.Zero);
            if(desktop==IntPtr.Zero) throw new Win32Exception(Marshal.GetLastWin32Error());
            job=CreateJobObjectW(IntPtr.Zero,null); if(job==IntPtr.Zero) throw new Win32Exception(Marshal.GetLastWin32Error());
            var limits=new EXTENDED_LIMITS(); limits.basic.flags=0x2000;
            Check(SetInformationJobObject(job,9,ref limits,(uint)Marshal.SizeOf(limits)));
            var security=new SECURITY_ATTRIBUTES {length=Marshal.SizeOf(typeof(SECURITY_ATTRIBUTES)),inherit=true};
            output=CreateFileW(stdout,0x40000000,1,ref security,2,0,IntPtr.Zero);
            error=CreateFileW(stderr,0x40000000,1,ref security,2,0,IntPtr.Zero);
            input=CreateFileW("NUL",0x80000000,3,ref security,3,0,IntPtr.Zero);
            foreach(var handle in new[]{output,error,input}) if(handle==new IntPtr(-1)) throw new Win32Exception(Marshal.GetLastWin32Error());
            var startup=new STARTUPINFO {cb=Marshal.SizeOf(typeof(STARTUPINFO)),desktop="WinSta0\\"+name,flags=0x100,input=input,output=output,error=error};
            var command=new StringBuilder(Quote(node)); foreach(string arg in args) command.Append(" ").Append(Quote(arg));
            Check(CreateProcessW(node,command,IntPtr.Zero,IntPtr.Zero,true,0x08000004,IntPtr.Zero,cwd,ref startup,out process));
            Check(AssignProcessToJobObject(job,process.process)); assigned=true;
            if(ResumeThread(process.thread)==0xffffffff) throw new Win32Exception(Marshal.GetLastWin32Error());
            uint wait; var timer=Stopwatch.StartNew();
            do {
                int count=0; EnumWindow countWindow=(window,parameter)=>{ count++; return true; };
                EnumDesktopWindows(desktop,countWindow,IntPtr.Zero); PeakWindows=Math.Max(PeakWindows,count);
                wait=WaitForSingleObject(process.process,100);
            } while(wait==0x102 && timer.Elapsed.TotalSeconds<timeout);
            if(wait==0x102) throw new TimeoutException("Isolated test timed out; only its own job will be stopped.");
            if(wait!=0) throw new Win32Exception(Marshal.GetLastWin32Error());
            uint code; Check(GetExitCodeProcess(process.process,out code)); return unchecked((int)code);
        } finally {
            if(process.process!=IntPtr.Zero && !assigned) TerminateProcess(process.process,1);
            if(job!=IntPtr.Zero) CloseHandle(job);
            if(process.thread!=IntPtr.Zero) CloseHandle(process.thread);
            if(process.process!=IntPtr.Zero) { WaitForSingleObject(process.process,5000); CloseHandle(process.process); }
            foreach(var handle in new[]{input,output,error}) if(handle!=IntPtr.Zero && handle!=new IntPtr(-1)) CloseHandle(handle);
            if(desktop!=IntPtr.Zero) CloseDesktop(desktop);
        }
    }
}
'@

$before = [MicaTestDesktop]::InputDesktop()
if ($before -ne 'Default') { throw 'The current input desktop is not Default; no GUI test was started.' }
$name = 'MicaTest-' + [Guid]::NewGuid().ToString('N')
$previous = $env:MICA_TEST_DESKTOP
$stdout = Join-Path $logs 'stdout.log'
$stderr = Join-Path $logs 'stderr.log'
try {
    $env:MICA_TEST_DESKTOP = 'WinSta0\' + $name
    $code = [MicaTestDesktop]::Run($name,$node,[string[]](@($script) + @($parsed)),$root,$stdout,$stderr,$TimeoutSeconds)
} finally {
    if ($null -eq $previous) { Remove-Item Env:\MICA_TEST_DESKTOP -ErrorAction SilentlyContinue }
    else { $env:MICA_TEST_DESKTOP = $previous }
    if (Test-Path -LiteralPath $stdout) { Get-Content -LiteralPath $stdout }
    if (Test-Path -LiteralPath $stderr) { Get-Content -LiteralPath $stderr }
    Write-Output ('ISOLATED_DESKTOP_RECEIPT ' + (@{desktop=('WinSta0\'+$name);inputBefore=$before;inputAfter=[MicaTestDesktop]::InputDesktop();privateWindowsObserved=[MicaTestDesktop]::PeakWindows;logs=$logs} | ConvertTo-Json -Compress))
}
exit $code
