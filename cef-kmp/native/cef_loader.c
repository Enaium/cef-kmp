/*
 * Runtime loader for libcef used by the Kotlin/Native binding.
 *
 * The CEF C API entry points are resolved with dlopen/dlsym (or
 * LoadLibrary/GetProcAddress on Windows) so the linked Kotlin/Native binary
 * has no load-time dependency on libcef and can pick the CEF minimal
 * distribution directory at runtime.
 */

#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>

#if defined(_WIN32)
#include <direct.h>
#endif

#if defined(_WIN32)
#include <windows.h>
static HMODULE g_library;
static void* load_symbol(const char* name) {
  return (void*)GetProcAddress(g_library, name);
}
#else
#include <dlfcn.h>
static void* g_library;
static void* load_symbol(const char* name) {
  return dlsym(g_library, name);
}
#endif
#if defined(__APPLE__)
#include <CoreFoundation/CoreFoundation.h>
#include <pthread.h>
#endif

#include "cef_loader.h"

#define CEF_KMP_API_VERSION_EXPERIMENTAL 999999

static const char* (*p_api_hash)(int, int);
static int (*p_execute_process)(const cef_main_args_t*, cef_app_t*, void*);
static int (*p_initialize)(const cef_main_args_t*, const cef_settings_t*, cef_app_t*, void*);
static int (*p_get_exit_code)(void);
static void (*p_shutdown)(void);
static void (*p_do_message_loop_work)(void);
static int (*p_create_browser)(const cef_window_info_t*, cef_client_t*, const cef_string_t*,
                               const cef_browser_settings_t*, cef_dictionary_value_t*,
                               cef_request_context_t*);
static void (*p_string_userfree_free)(cef_string_t*);

int cef_kmp_is_main_thread(void) {
#if defined(__APPLE__)
  return pthread_main_np() != 0;
#else
  return 1;
#endif
}

int cef_kmp_mkdir(const char* path) {
#if defined(_WIN32)
  return _mkdir(path);
#else
  return mkdir(path, 0755);
#endif
}

int cef_kmp_load_library(const char* path) {
  if (g_library) return 1;
#if defined(_WIN32)
  char normalized[4096];
  size_t path_length = strlen(path);
  if (path_length < sizeof(normalized)) {
    for (size_t i = 0; i <= path_length; ++i) {
      normalized[i] = path[i] == '/' ? '\\' : path[i];
    }
  } else {
    normalized[0] = '\0';
  }
  const char* load_path = normalized[0] ? normalized : path;
  g_library = LoadLibraryExA(load_path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
  if (!g_library) {
    DWORD altered_error = GetLastError();
    g_library = LoadLibraryA(load_path);
    if (!g_library) {
      fprintf(stderr, "cef-kmp: LoadLibraryEx failed for %s (error %lu), LoadLibrary fallback failed (error %lu)\n",
              load_path, (unsigned long)altered_error, (unsigned long)GetLastError());
    }
  }
#else
  g_library = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
  if (!g_library) {
    fprintf(stderr, "cef-kmp: dlopen failed for %s: %s\n", path, dlerror());
    return 0;
  }
#endif
  if (!g_library) {
    fprintf(stderr, "cef-kmp: could not load CEF library: %s\n", path);
    return 0;
  }
  p_api_hash = (const char* (*)(int, int))load_symbol("cef_api_hash");
  p_execute_process = (int (*)(const cef_main_args_t*, cef_app_t*, void*))load_symbol("cef_execute_process");
  p_initialize =
      (int (*)(const cef_main_args_t*, const cef_settings_t*, cef_app_t*, void*))load_symbol("cef_initialize");
  p_get_exit_code = (int (*)(void))load_symbol("cef_get_exit_code");
  p_shutdown = (void (*)(void))load_symbol("cef_shutdown");
  p_do_message_loop_work = (void (*)(void))load_symbol("cef_do_message_loop_work");
  p_create_browser = (int (*)(const cef_window_info_t*, cef_client_t*, const cef_string_t*,
                              const cef_browser_settings_t*, cef_dictionary_value_t*,
                              cef_request_context_t*))load_symbol("cef_browser_host_create_browser");
  p_string_userfree_free = (void (*)(cef_string_t*))load_symbol("cef_string_userfree_utf16_free");
  if (!p_execute_process || !p_initialize || !p_shutdown || !p_do_message_loop_work || !p_create_browser ||
      !p_api_hash) {
    fprintf(stderr, "cef-kmp: libcef at %s is missing required C API symbols\n", path);
    return 0;
  }
  // Configures the C API version before any CEF struct is passed across the boundary.
  p_api_hash(CEF_KMP_API_VERSION_EXPERIMENTAL, 0);
  return 1;
}

const char* cef_kmp_api_hash(void) {
  if (!p_api_hash) return NULL;
  return p_api_hash(CEF_KMP_API_VERSION_EXPERIMENTAL, 0);
}

int cef_kmp_execute_process(const cef_main_args_t* args, cef_app_t* app, void* sandbox) {
  if (!p_execute_process) return -1;
  return p_execute_process(args, app, sandbox);
}

int cef_kmp_initialize(const cef_main_args_t* args,
                       const cef_settings_t* settings,
                       cef_app_t* app,
                       void* sandbox) {
  if (!p_initialize) return 0;
  return p_initialize(args, settings, app, sandbox);
}

int cef_kmp_get_exit_code(void) {
  return p_get_exit_code ? p_get_exit_code() : -1;
}

void cef_kmp_shutdown(void) {
  if (p_shutdown) p_shutdown();
}

void cef_kmp_do_message_loop_work(void) {
  if (p_do_message_loop_work) p_do_message_loop_work();
}

int cef_kmp_browser_host_create_browser(const cef_window_info_t* window,
                                        cef_client_t* client,
                                        const cef_string_t* url,
                                        const cef_browser_settings_t* settings) {
  if (!p_create_browser) return 0;
  return p_create_browser(window, client, url, settings, NULL, NULL);
}

void cef_kmp_string_userfree_free(cef_string_t* str) {
  if (p_string_userfree_free) p_string_userfree_free(str);
}

void* cef_kmp_current_module(void) {
#if defined(_WIN32)
  return (void*)GetModuleHandleA(NULL);
#else
  return NULL;
#endif
}

#if defined(__APPLE__)
static CFRunLoopTimerRef g_message_pump_timer = NULL;
static void (*g_message_pump_callback)(void) = NULL;

static void cef_kmp_mac_timer_fired(CFRunLoopTimerRef timer, void* info) {
  (void)timer;
  (void)info;
  if (g_message_pump_callback) g_message_pump_callback();
}

int cef_kmp_mac_start_message_pump(void (*callback)(void)) {
  if (g_message_pump_timer) return 1;
  g_message_pump_callback = callback;
  CFRunLoopTimerContext context = {0, NULL, NULL, NULL, NULL};
  g_message_pump_timer = CFRunLoopTimerCreate(kCFAllocatorDefault, CFAbsoluteTimeGetCurrent(), 0.01, 0, 0,
                                              cef_kmp_mac_timer_fired, &context);
  if (!g_message_pump_timer) return 0;
  CFRunLoopAddTimer(CFRunLoopGetMain(), g_message_pump_timer, kCFRunLoopCommonModes);
  return 1;
}

void cef_kmp_mac_stop_message_pump(void) {
  if (g_message_pump_timer) {
    CFRunLoopTimerInvalidate(g_message_pump_timer);
    CFRelease(g_message_pump_timer);
    g_message_pump_timer = NULL;
  }
  g_message_pump_callback = NULL;
}
#else
int cef_kmp_mac_start_message_pump(void (*callback)(void)) {
  (void)callback;
  return 0;
}

void cef_kmp_mac_stop_message_pump(void) {}
#endif
