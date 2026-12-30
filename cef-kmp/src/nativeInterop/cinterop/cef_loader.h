#ifndef CEF_KMP_CEF_LOADER_H_
#define CEF_KMP_CEF_LOADER_H_

#include "include/capi/cef_app_capi.h"
#include "include/capi/cef_browser_capi.h"
#include "include/capi/cef_browser_process_handler_capi.h"
#include "include/capi/cef_client_capi.h"
#include "include/capi/cef_command_line_capi.h"
#include "include/capi/cef_display_handler_capi.h"
#include "include/capi/cef_frame_capi.h"
#include "include/capi/cef_life_span_handler_capi.h"
#include "include/capi/cef_load_handler_capi.h"
#include "include/capi/cef_render_handler_capi.h"

#ifdef __cplusplus
extern "C" {
#endif

// Loads libcef (library path resolved by the caller) and resolves the C API
// entry points. Returns 1 on success, 0 on failure (missing file or symbol).
int cef_kmp_load_library(const char* path);
const char* cef_kmp_api_hash(void);
int cef_kmp_execute_process(const cef_main_args_t* args, cef_app_t* app, void* sandbox);
int cef_kmp_initialize(const cef_main_args_t* args,
                       const cef_settings_t* settings,
                       cef_app_t* app,
                       void* sandbox);
int cef_kmp_get_exit_code(void);
void cef_kmp_shutdown(void);
void cef_kmp_do_message_loop_work(void);
int cef_kmp_browser_host_create_browser(const cef_window_info_t* window,
                                        cef_client_t* client,
                                        const cef_string_t* url,
                                        const cef_browser_settings_t* settings);
void cef_kmp_string_userfree_free(cef_string_t* str);
void* cef_kmp_current_module(void);
// Creates a directory (single level). Returns 0 on success or if it already exists.
int cef_kmp_mkdir(const char* path);
// Whether the calling thread is the platform main application thread (macOS).
int cef_kmp_is_main_thread(void);
// Drives cef_do_message_loop_work on the main CFRunLoop (macOS only; no-op elsewhere).
int cef_kmp_mac_start_message_pump(void (*callback)(void));
void cef_kmp_mac_stop_message_pump(void);

#ifdef __cplusplus
}
#endif

#endif  // CEF_KMP_CEF_LOADER_H_
