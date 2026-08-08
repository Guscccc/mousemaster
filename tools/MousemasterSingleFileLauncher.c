#define UNICODE
#define _UNICODE

#include <windows.h>
#include <shellapi.h>
#include <string.h>
#include <wchar.h>

#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "user32.lib")

#define BUNDLE_HEADER_SIZE 60
#define BUNDLE_VERSION 1
#define COPY_BUFFER_SIZE (1024 * 1024)
#define COMMAND_BUFFER_SIZE 32768
#define PATH_BUFFER_SIZE 32768

#pragma pack(push, 1)
typedef struct {
    char magic[8];
    DWORD version;
    ULONGLONG payloadOffset;
    ULONGLONG payloadSize;
    ULONGLONG vcruntimeOffset;
    ULONGLONG vcruntimeSize;
    ULONGLONG vcruntime1Offset;
    ULONGLONG vcruntime1Size;
} BundleHeader;
#pragma pack(pop)

static const char bundleMagic[8] = {'M', 'M', 'S', 'T', 'U', 'B', '0', '1'};

static BOOL appendText(wchar_t *buffer, size_t capacity, size_t *length,
                       const wchar_t *text) {
    size_t textLength = wcslen(text);
    if (*length + textLength >= capacity)
        return FALSE;
    wmemcpy(buffer + *length, text, textLength);
    *length += textLength;
    buffer[*length] = L'\0';
    return TRUE;
}

static BOOL appendChar(wchar_t *buffer, size_t capacity, size_t *length,
                       wchar_t character) {
    if (*length + 1 >= capacity)
        return FALSE;
    buffer[(*length)++] = character;
    buffer[*length] = L'\0';
    return TRUE;
}

static BOOL appendQuotedArgument(wchar_t *buffer, size_t capacity,
                                 size_t *length, const wchar_t *argument) {
    size_t backslashes = 0;
    if ((*length != 0 && !appendChar(buffer, capacity, length, L' ')) ||
        !appendChar(buffer, capacity, length, L'"'))
        return FALSE;
    for (const wchar_t *character = argument;; character++) {
        if (*character == L'\\') {
            backslashes++;
            continue;
        }
        if (*character == L'"') {
            for (size_t i = 0; i < backslashes * 2 + 1; i++)
                if (!appendChar(buffer, capacity, length, L'\\'))
                    return FALSE;
            if (!appendChar(buffer, capacity, length, L'"'))
                return FALSE;
            backslashes = 0;
            continue;
        }
        for (size_t i = 0; i < backslashes; i++)
            if (!appendChar(buffer, capacity, length, L'\\'))
                return FALSE;
        backslashes = 0;
        if (*character == L'\0')
            break;
        if (!appendChar(buffer, capacity, length, *character))
            return FALSE;
    }
    for (size_t i = 0; i < backslashes * 2; i++)
        if (!appendChar(buffer, capacity, length, L'\\'))
            return FALSE;
    return appendChar(buffer, capacity, length, L'"');
}

static BOOL validRange(ULONGLONG offset, ULONGLONG size,
                       ULONGLONG fileSize) {
    return offset <= fileSize && size <= fileSize - offset;
}

static BOOL readBundleHeader(HANDLE input, BundleHeader *header,
                             ULONGLONG *fileSize) {
    LARGE_INTEGER size;
    LARGE_INTEGER position;
    DWORD bytesRead;
    if (!GetFileSizeEx(input, &size) || size.QuadPart < BUNDLE_HEADER_SIZE)
        return FALSE;
    *fileSize = (ULONGLONG) size.QuadPart;
    position.QuadPart = -(LONGLONG) BUNDLE_HEADER_SIZE;
    if (!SetFilePointerEx(input, position, NULL, FILE_END) ||
        !ReadFile(input, header, BUNDLE_HEADER_SIZE, &bytesRead, NULL) ||
        bytesRead != BUNDLE_HEADER_SIZE)
        return FALSE;
    return memcmp(header->magic, bundleMagic, sizeof(bundleMagic)) == 0 &&
           header->version == BUNDLE_VERSION &&
           validRange(header->payloadOffset, header->payloadSize, *fileSize) &&
           validRange(header->vcruntimeOffset, header->vcruntimeSize, *fileSize) &&
           validRange(header->vcruntime1Offset, header->vcruntime1Size, *fileSize);
}

static BOOL extractRange(HANDLE input, ULONGLONG offset, ULONGLONG size,
                         const wchar_t *path) {
    HANDLE output;
    LARGE_INTEGER position;
    BYTE *buffer;
    BOOL success = FALSE;

    position.QuadPart = (LONGLONG) offset;
    if (!SetFilePointerEx(input, position, NULL, FILE_BEGIN))
        return FALSE;
    output = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                         FILE_ATTRIBUTE_NORMAL, NULL);
    if (output == INVALID_HANDLE_VALUE)
        return FALSE;
    buffer = (BYTE *) HeapAlloc(GetProcessHeap(), 0, COPY_BUFFER_SIZE);
    if (buffer != NULL) {
        success = TRUE;
        while (size > 0) {
            DWORD requested = (DWORD) (size > COPY_BUFFER_SIZE
                                       ? COPY_BUFFER_SIZE : size);
            DWORD bytesRead;
            DWORD bytesWritten;
            if (!ReadFile(input, buffer, requested, &bytesRead, NULL) ||
                bytesRead != requested ||
                !WriteFile(output, buffer, bytesRead, &bytesWritten, NULL) ||
                bytesWritten != bytesRead) {
                success = FALSE;
                break;
            }
            size -= bytesRead;
        }
        HeapFree(GetProcessHeap(), 0, buffer);
    }
    CloseHandle(output);
    if (!success)
        DeleteFileW(path);
    return success;
}

static BOOL createExtractionDirectory(wchar_t *directory, size_t capacity) {
    wchar_t temporaryPath[PATH_BUFFER_SIZE];
    DWORD length = GetTempPathW((DWORD) (sizeof(temporaryPath) /
                                         sizeof(temporaryPath[0])),
                                temporaryPath);
    if (length == 0 || length >= sizeof(temporaryPath) /
                        sizeof(temporaryPath[0]))
        return FALSE;
    for (DWORD attempt = 0; attempt < 100; attempt++) {
        if (_snwprintf_s(directory, capacity, _TRUNCATE,
                         L"%smousemaster-single-%lu-%llu-%lu",
                         temporaryPath, GetCurrentProcessId(),
                         GetTickCount64(), attempt) < 0)
            return FALSE;
        if (CreateDirectoryW(directory, NULL))
            return TRUE;
        if (GetLastError() != ERROR_ALREADY_EXISTS)
            return FALSE;
    }
    return FALSE;
}

static void showError(const wchar_t *message) {
    MessageBoxW(NULL, message, L"Mousemaster", MB_OK | MB_ICONERROR);
}

static int runBundledMousemaster(void) {
    wchar_t launcherPath[PATH_BUFFER_SIZE];
    wchar_t extractionDirectory[PATH_BUFFER_SIZE] = {0};
    wchar_t payloadPath[PATH_BUFFER_SIZE] = {0};
    wchar_t vcruntimePath[PATH_BUFFER_SIZE] = {0};
    wchar_t vcruntime1Path[PATH_BUFFER_SIZE] = {0};
    wchar_t command[COMMAND_BUFFER_SIZE];
    BundleHeader header;
    HANDLE input = INVALID_HANDLE_VALUE;
    LPWSTR *arguments = NULL;
    PROCESS_INFORMATION process = {0};
    STARTUPINFOW startup = {0};
    ULONGLONG fileSize;
    DWORD childExitCode;
    DWORD launcherPathLength;
    int argumentCount;
    int result = 1;
    BOOL directoryCreated = FALSE;

    launcherPathLength = GetModuleFileNameW(NULL, launcherPath,
                                             (DWORD) (sizeof(launcherPath) /
                                                      sizeof(launcherPath[0])));
    if (launcherPathLength == 0 || launcherPathLength >= sizeof(launcherPath) /
                                   sizeof(launcherPath[0])) {
        showError(L"Unable to find the launcher executable.");
        return 1;
    }
    input = CreateFileW(launcherPath, GENERIC_READ, FILE_SHARE_READ, NULL,
                        OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (input == INVALID_HANDLE_VALUE || !readBundleHeader(input, &header,
                                                            &fileSize)) {
        showError(L"This executable does not contain a valid Mousemaster bundle.");
        goto cleanup;
    }
    if (!createExtractionDirectory(extractionDirectory,
                                   sizeof(extractionDirectory) /
                                   sizeof(extractionDirectory[0]))) {
        showError(L"Unable to create the temporary extraction directory.");
        goto cleanup;
    }
    directoryCreated = TRUE;
    if (_snwprintf_s(payloadPath, sizeof(payloadPath) / sizeof(payloadPath[0]),
                     _TRUNCATE, L"%s\\mousemaster-payload.exe",
                     extractionDirectory) < 0 ||
        _snwprintf_s(vcruntimePath, sizeof(vcruntimePath) /
                     sizeof(vcruntimePath[0]), _TRUNCATE,
                     L"%s\\VCRUNTIME140.dll", extractionDirectory) < 0 ||
        _snwprintf_s(vcruntime1Path, sizeof(vcruntime1Path) /
                     sizeof(vcruntime1Path[0]), _TRUNCATE,
                     L"%s\\VCRUNTIME140_1.dll", extractionDirectory) < 0 ||
        !extractRange(input, header.payloadOffset, header.payloadSize,
                      payloadPath) ||
        !extractRange(input, header.vcruntimeOffset, header.vcruntimeSize,
                      vcruntimePath) ||
        !extractRange(input, header.vcruntime1Offset, header.vcruntime1Size,
                      vcruntime1Path)) {
        showError(L"Unable to extract the Mousemaster bundle.");
        goto cleanup;
    }
    arguments = CommandLineToArgvW(GetCommandLineW(), &argumentCount);
    if (arguments == NULL) {
        showError(L"Unable to parse the Mousemaster command line.");
        goto cleanup;
    }
    command[0] = L'\0';
    {
        size_t commandLength = 0;
        if (!appendQuotedArgument(command,
                                  sizeof(command) / sizeof(command[0]),
                                  &commandLength, payloadPath)) {
            showError(L"The Mousemaster command line is too long.");
            goto cleanup;
        }
    }
    {
        size_t commandLength = wcslen(command);
        for (int i = 1; i < argumentCount; i++) {
            if (!appendQuotedArgument(command,
                                      sizeof(command) / sizeof(command[0]),
                                      &commandLength, arguments[i])) {
                showError(L"The Mousemaster command line is too long.");
                goto cleanup;
            }
        }
    }
    startup.cb = sizeof(startup);
    if (!CreateProcessW(payloadPath, command, NULL, NULL, FALSE, 0, NULL, NULL,
                        &startup, &process)) {
        showError(L"Unable to start Mousemaster from the bundle.");
        goto cleanup;
    }
    WaitForSingleObject(process.hProcess, INFINITE);
    if (!GetExitCodeProcess(process.hProcess, &childExitCode))
        result = 1;
    else
        result = (int) childExitCode;
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    process.hThread = NULL;
    process.hProcess = NULL;

cleanup:
    if (arguments != NULL)
        LocalFree(arguments);
    if (process.hThread != NULL)
        CloseHandle(process.hThread);
    if (process.hProcess != NULL)
        CloseHandle(process.hProcess);
    if (input != INVALID_HANDLE_VALUE)
        CloseHandle(input);
    if (directoryCreated) {
        DeleteFileW(payloadPath);
        DeleteFileW(vcruntimePath);
        DeleteFileW(vcruntime1Path);
        RemoveDirectoryW(extractionDirectory);
    }
    return result;
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE previousInstance,
                    PWSTR commandLine, int showCommand) {
    (void) instance;
    (void) previousInstance;
    (void) commandLine;
    (void) showCommand;
    return runBundledMousemaster();
}
