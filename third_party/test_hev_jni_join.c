/* Host regression: exercise the real JNI lifecycle with injected join failures.
 * gcc -std=gnu11 -pthread -I<JDK>/include -I<JDK>/include/win32
 *     -Ihev-socks5-tunnel/src/misc test_hev_jni_join.c -o test_hev_jni_join.exe
 * On Unix, use the JDK's include/linux (or include/darwin) instead of win32.
 */
#include <assert.h>
#include <errno.h>
#include <pthread.h>
#include <stddef.h>

static int join_result;
static int prepare_calls;
static int quit_calls;
static int test_join (pthread_t thread, void **value) { return join_result; }

#define ANDROID 1
#define pthread_join test_join
#include "hev-socks5-tunnel/src/hev-jni.c"
#undef pthread_join

int hev_socks5_tunnel_main (const char *path, int fd) { return 0; }
void hev_socks5_tunnel_prepare (void) { prepare_calls++; }
int hev_socks5_tunnel_is_ready (void) { return 0; }
void hev_socks5_tunnel_quit (void) { quit_calls++; }
void hev_socks5_tunnel_stats (size_t *a, size_t *b, size_t *c, size_t *d) {}

int main (void)
{
    pthread_mutex_init (&mutex, NULL);
    thread_joinable = 1;
    atomic_store (&is_running, 1);
    join_result = EINVAL;
    assert (native_stop_service (NULL, NULL) == JNI_FALSE);
    assert (thread_joinable == 1);
    assert (atomic_load (&is_running) == 1);
    assert (quit_calls == 1);
    /* Even an exited but unjoined worker must block replacement. NULL env is
     * deliberate: a broken implementation would continue into JNI allocation. */
    atomic_store (&is_running, 0);
    assert (native_start_service (NULL, NULL, NULL, 42) == JNI_FALSE);
    assert (thread_joinable == 1);
    assert (prepare_calls == 0);
    assert (native_stop_service (NULL, NULL) == JNI_FALSE);
    assert (thread_joinable == 1);
    join_result = 0;
    assert (native_stop_service (NULL, NULL) == JNI_TRUE);
    assert (thread_joinable == 0);
    assert (atomic_load (&is_running) == 0);
    assert (native_stop_service (NULL, NULL) == JNI_TRUE);
    return 0;
}
