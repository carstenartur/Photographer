// SPDX-License-Identifier: MIT
#define _POSIX_C_SOURCE 200809L
#include "pce_reference.h"
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

static struct pce_runtime runtime;
static uint8_t storage[PCE_MAX_IMAGE];

static bool read_key(const char *path, uint8_t key[32]) {
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return false;
    struct stat status;
    bool ok = fstat(fd, &status) == 0 && S_ISREG(status.st_mode) && status.st_size == 32;
    uint8_t bytes[33];
    size_t size = 0;
    while (ok && size < sizeof bytes) {
        ssize_t count = read(fd, bytes + size, sizeof bytes - size);
        if (count < 0 && errno == EINTR) continue;
        if (count < 0) ok = false;
        if (count <= 0) break;
        size += (size_t)count;
    }
    if (close(fd) != 0 || size != 32) ok = false;
    if (ok) memcpy(key, bytes, 32);
    pce_wipe(bytes, sizeof bytes);
    return ok;
}

static int64_t milliseconds(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

/* Socket reads and writes for one exchange share an absolute deadline.
 * Trusted module callbacks run synchronously and may block the process. */
static bool transfer(int fd, uint8_t *buffer, size_t count, bool sending, int64_t deadline) {
    struct pollfd watched = {fd, sending ? POLLOUT : POLLIN, 0};
    while (count != 0) {
        int64_t now = milliseconds();
        if (now < 0 || deadline <= now) return false;
        int ready = poll(&watched, 1, (int)(deadline - now));
        if (ready < 0 && errno == EINTR) continue;
        if (ready <= 0) return false;
        ssize_t n = sending ? send(fd, buffer, count, 0) : recv(fd, buffer, count, 0);
        if (n < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)) continue;
        if (n <= 0) return false;
        count -= (size_t)n;
        buffer += (size_t)n;
    }
    return true;
}

static void serve(int fd) {
    int flags = fcntl(fd, F_GETFL);
    if (flags == -1 || fcntl(fd, F_SETFL, flags | O_NONBLOCK) == -1) return;
    uint8_t frame[PCE_MAX_FRAME];
    struct pce_session session;
    pce_open(&session, &runtime);
    for (;;) {
        int64_t now = milliseconds();
        if (now < 0) break;
        int64_t deadline = now + 10000;
        if (!transfer(fd, frame, PCE_HEADER, false, deadline)) break;
        size_t size = pce_request_size(frame);
        if (!size || !transfer(fd, frame + PCE_HEADER, size - PCE_HEADER, false, deadline)) break;
        size_t response = pce_exchange(&session, frame, size);
        if (!response || !transfer(fd, session.response, response, true, deadline)) break;
    }
    pce_wipe(frame, sizeof frame);
    pce_close(&session);
}

static int listen_on_loopback(uint16_t port) {
    struct sockaddr_in address = {.sin_family = AF_INET, .sin_port = htons(port),
                                  .sin_addr = {.s_addr = htonl(INADDR_LOOPBACK)}};
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd == -1) return -1;
    socklen_t address_size = sizeof address;
    if (bind(fd, (struct sockaddr *)&address, sizeof address) != 0 || listen(fd, 4) != 0 ||
        getsockname(fd, (struct sockaddr *)&address, &address_size) != 0) {
        close(fd);
        return -1;
    }
    if (printf("PCE_PORT=%u\n", (unsigned)ntohs(address.sin_port)) < 0 || fflush(stdout) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

int main(int argc, char **argv) {
    char *end = NULL;
    const char *port_arg = NULL, *key_file = NULL;
    for (int i = 1; i + 1 < argc; i += 2) {
        if (strcmp(argv[i], "--port") == 0 && !port_arg) port_arg = argv[i+1];
        else if (strcmp(argv[i], "--key-file") == 0 && !key_file) key_file = argv[i+1];
        else break;
    }
    if (argc != 5 || !port_arg || !key_file || port_arg[0] < '0' || port_arg[0] > '9') {
        fprintf(stderr, "Usage: pce-reference --port PORT --key-file PATH\n");
        return 2;
    }
    errno = 0;
    unsigned long port = strtoul(port_arg, &end, 10);
    if (errno || *end != '\0' || port > UINT16_MAX) {
        fprintf(stderr, "Invalid TCP port.\n");
        return 2;
    }
    uint8_t key[32] = {0};
    bool initialized = read_key(key_file, key) &&
        pce_init(&runtime, &pce_reference_platform, key, storage, sizeof storage);
    pce_wipe(key, sizeof key);
    if (!initialized) {
        fprintf(stderr, "A readable regular file containing exactly 32 key bytes is required.\n");
        return 2;
    }
    if (signal(SIGPIPE, SIG_IGN) == SIG_ERR) return 1;
    int listener = listen_on_loopback((uint16_t)port);
    if (listener == -1) {
        perror("listen on loopback");
        return 1;
    }
    for (;;) {
        int fd = accept(listener, NULL, NULL);
        if (fd == -1 && errno == EINTR) continue;
        if (fd == -1) break;
        serve(fd);
        close(fd);
    }
    perror("accept");
    close(listener);
    return 1;
}
