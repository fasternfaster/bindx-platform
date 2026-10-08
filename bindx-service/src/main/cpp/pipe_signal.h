#pragma once

#include <android/log.h>
#include <signal.h>

// Process-wide. SIG_IGN stays installed across threads; a later native runtime
// can still restore SIG_DFL, so callers re-assert immediately before a Lane 2 write.
inline void bindx_ignore_sigpipe() {
    if (signal(SIGPIPE, SIG_IGN) == SIG_ERR) {
        __android_log_print(ANDROID_LOG_ERROR, "BindXIpc", "signal(SIGPIPE, SIG_IGN) failed");
    }
}
