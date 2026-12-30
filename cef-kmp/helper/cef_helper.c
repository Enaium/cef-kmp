/*
 * CEF subprocess helper.
 *
 * Every CEF application must re-launch a helper executable for its renderer,
 * GPU and utility processes. The helper calls cef_execute_process() before
 * touching any other CEF API. It locates libcef relative to its own directory
 * inside a CEF minimal distribution ("<dist>/cef_helper") or through the
 * CEF_KMP_LIBRARY_PATH environment variable when deployed elsewhere.
 *
 * This file intentionally does not include CEF headers so it can be compiled
 * for every desktop target with a plain C compiler.
 */

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(_WIN32)
#include <windows.h>
typedef struct {
  void* instance;
} cef_main_args_t;
#else
#include <dlfcn.h>
#include <unistd.h>
#if defined(__APPLE__)
#include <mach-o/dyld.h>
#endif
typedef struct {
  int argc;
  char** argv;
} cef_main_args_t;
#endif

#define CEF_KMP_API_VERSION_EXPERIMENTAL 999999

static int get_executable_dir(char* out, size_t capacity) {
#if defined(_WIN32)
  DWORD length = GetModuleFileNameA(NULL, out, (DWORD)capacity);
  if (length == 0 || length >= capacity) return 0;
  char* slash = strrchr(out, '\\');
  if (!slash) slash = strrchr(out, '/');
  if (!slash) return 0;
  *slash = '\0';
  return 1;
#elif defined(__APPLE__)
  char buffer[4096];
  uint32_t size = sizeof(buffer);
  if (_NSGetExecutablePath(buffer, &size) != 0) return 0;
  char resolved[4096];
  if (!realpath(buffer, resolved)) return 0;
  if (strlen(resolved) >= capacity) return 0;
  strcpy(out, resolved);
  char* slash = strrchr(out, '/');
  if (!slash) return 0;
  *slash = '\0';
  return 1;
#else
  char buffer[4096];
  ssize_t length = readlink("/proc/self/exe", buffer, sizeof(buffer) - 1);
  if (length <= 0) return 0;
  buffer[length] = '\0';
  if (strlen(buffer) >= capacity) return 0;
  strcpy(out, buffer);
  char* slash = strrchr(out, '/');
  if (!slash) return 0;
  *slash = '\0';
  return 1;
#endif
}

int main(int argc, char** argv) {
  char path[4096];
  const char* override_path = getenv("CEF_KMP_LIBRARY_PATH");
  if (override_path && override_path[0]) {
    snprintf(path, sizeof(path), "%s", override_path);
  } else {
    char dir[4096];
    if (!get_executable_dir(dir, sizeof(dir))) {
      fprintf(stderr, "cef_helper: unable to resolve executable directory\n");
      return 1;
    }
#if defined(_WIN32)
    snprintf(path, sizeof(path), "%s\\Release\\libcef.dll", dir);
#elif defined(__APPLE__)
    snprintf(path, sizeof(path),
             "%s/Release/Chromium Embedded Framework.framework/Chromium Embedded Framework",
             dir);
#else
    snprintf(path, sizeof(path), "%s/Release/libcef.so", dir);
#endif
  }

#if defined(_WIN32)
  HMODULE library = LoadLibraryExA(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (!library) library = LoadLibraryA(path);
  if (!library) {
    fprintf(stderr, "cef_helper: LoadLibrary failed for %s (error %lu)\n", path,
            (unsigned long)GetLastError());
    return 1;
  }
  const char* (*api_hash)(int, int) =
      (const char* (*)(int, int))GetProcAddress(library, "cef_api_hash");
  int (*execute_process)(const cef_main_args_t*, void*, void*) =
      (int (*)(const cef_main_args_t*, void*, void*))GetProcAddress(library, "cef_execute_process");
#else
  void* library = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
  if (!library) {
    fprintf(stderr, "cef_helper: dlopen failed for %s: %s\n", path, dlerror());
    return 1;
  }
  const char* (*api_hash)(int, int) =
      (const char* (*)(int, int))dlsym(library, "cef_api_hash");
  int (*execute_process)(const cef_main_args_t*, void*, void*) =
      (int (*)(const cef_main_args_t*, void*, void*))dlsym(library, "cef_execute_process");
#endif
  if (!execute_process) {
    fprintf(stderr, "cef_helper: cef_execute_process was not found in %s\n", path);
    return 1;
  }
  // Configures the C API version before any other CEF entry point is used.
  if (api_hash) api_hash(CEF_KMP_API_VERSION_EXPERIMENTAL, 0);

  cef_main_args_t main_args;
#if defined(_WIN32)
  main_args.instance = GetModuleHandleA(NULL);
#else
  main_args.argc = argc;
  main_args.argv = argv;
#endif
  int result = execute_process(&main_args, NULL, NULL);
  return result < 0 ? 0 : result;
}
