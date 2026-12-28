using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;

// Keep the executable name and command line intact for WindowsUiAccess's respawn.
// The Java launcher library runs Mousemaster in this process.
internal static class MousemasterPortableLauncher
{
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool SetDllDirectory(string directory);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr LoadLibraryEx(string path, IntPtr file, uint flags);

    [DllImport("jli.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int JLI_Launch(int argc,
        [In, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPStr)] string[] argv,
        int jargc, IntPtr jargv, int appclassc, IntPtr appclassv,
        string fullversion, string dotversion, string pname, string lname,
        byte javaargs, byte cpwildcard, byte javaw, int ergo);

    private static void CheckDirectory(string path, SecurityIdentifier owner)
    {
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0 ||
            !owner.Equals(Directory.GetAccessControl(path).GetOwner(typeof(SecurityIdentifier))))
            throw new IOException("Untrusted runtime directory " + path);
    }

    private static string UnpackRuntime()
    {
        Assembly assembly = Assembly.GetExecutingAssembly();
        // A UIAccess restart reuses the completed image. An elevated launch must
        // never load a runtime that a lower-privileged user could have planted.
        WindowsIdentity user = WindowsIdentity.GetCurrent();
        bool elevated = new WindowsPrincipal(user).IsInRole(WindowsBuiltInRole.Administrator);
        var owner = elevated ? new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null)
                             : user.User;
        string temp = elevated ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "Temp")
                               : Path.GetTempPath();
        string root = Path.Combine(temp, "mousemaster-" + assembly.ManifestModule.ModuleVersionId.ToString("N"));
        if (!Directory.Exists(root))
        {
            var security = new DirectorySecurity();
            security.SetAccessRuleProtection(true, false);
            security.SetOwner(owner);
            security.AddAccessRule(new FileSystemAccessRule(owner, FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                PropagationFlags.None, AccessControlType.Allow));
            string staging = root + "-" + Guid.NewGuid().ToString("N");
            Directory.CreateDirectory(staging, security);
            CheckDirectory(staging, owner);
            try
            {
                using (Stream stream = assembly.GetManifestResourceStream("mousemaster.zip"))
                using (var archive = new ZipArchive(stream, ZipArchiveMode.Read))
                    archive.ExtractToDirectory(staging);
                try { Directory.Move(staging, root); }
                catch (IOException) { if (!Directory.Exists(root)) throw; }
            }
            finally
            {
                if (Directory.Exists(staging)) Directory.Delete(staging, true);
            }
        }
        CheckDirectory(root, owner);
        return root;
    }

    private static int Main(string[] args)
    {
        try
        {
            string root = UnpackRuntime();
            string bin = Path.Combine(root, "bin");
            const uint searchDllDirectoryAndSystem32 = 0x100 | 0x800;
            if (!SetDllDirectory(bin) ||
                LoadLibraryEx(Path.Combine(bin, "jli.dll"), IntPtr.Zero, searchDllDirectoryAndSystem32) == IntPtr.Zero)
                throw new Win32Exception();
            var argv = new List<string> { Path.Combine(bin, "java.exe"), "-jar", Path.Combine(root, "mousemaster.jar") };
            argv.AddRange(args);
            if (!Array.Exists(args, arg => arg.StartsWith("--configuration-file=", StringComparison.Ordinal)))
                argv.Add("--configuration-file=" + Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "mousemaster.properties"));
            return JLI_Launch(argv.Count, argv.ToArray(), 0, IntPtr.Zero, 0, IntPtr.Zero,
                "21", "21", "java", "java", 0, 0, 0, 0);
        }
        catch (Exception error)
        {
            Console.Error.WriteLine("Mousemaster launcher failed. " + error.Message);
            return 1;
        }
    }
}
