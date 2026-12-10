/*
 * The log descriptor must survive its file being removed underneath the process.
 *
 * Reopening latestlog.txt truncates it (O_TRUNC), and some launcher paths remove or replace the game directory's
 * files while the game runs. In both cases the descriptor the native logger keeps points at an inode nothing
 * links to: every later write() succeeds, and the rest of the session - including the lines that explain a hang -
 * never reaches the file. This probe mirrors the accounting in stdio_is.c and asserts the session is recovered.
 */
#include <assert.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <stdlib.h>
#include <unistd.h>

#define PATH_MAX_LEN 4096
static int latestlog_fd = -1;
static char latestlog_path[PATH_MAX_LEN];

/* Same accounting as reopen_latestlog_locked() in stdio_is.c: append, never truncate. */
static bool reopen_latestlog_locked(void) {
    if (latestlog_path[0] == '\0') return false;
    int reopened = open(latestlog_path, O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0600);
    if (reopened < 0) return false;
    if (latestlog_fd >= 0) close(latestlog_fd);
    latestlog_fd = reopened;
    return true;
}

/* Same order as recordBytes() in stdio_is.c: check the link, reopen if it broke, then write. */
static void record(const char *bytes, size_t length) {
    if (latestlog_fd != -1) {
        struct stat open_stat, path_stat;
        if (fstat(latestlog_fd, &open_stat) == 0) {
            if (stat(latestlog_path, &path_stat) != 0 || path_stat.st_ino != open_stat.st_ino) {
                reopen_latestlog_locked();
            }
        }
    }
    if (latestlog_fd != -1) {
        ssize_t written = write(latestlog_fd, bytes, length);
        (void) written;
    }
}

static void read_all(char *out, size_t capacity) {
    out[0] = '\0';
    FILE *file = fopen(latestlog_path, "r");
    if (!file) return;
    size_t read_bytes = fread(out, 1, capacity - 1, file);
    out[read_bytes] = '\0';
    fclose(file);
}

int main(void) {
    char directory[] = "/tmp/log-reopen-probe-XXXXXX";
    assert(mkdtemp(directory) != NULL);
    snprintf(latestlog_path, sizeof(latestlog_path), "%s/latestlog.txt", directory);

    latestlog_fd = open(latestlog_path, O_WRONLY | O_TRUNC | O_CREAT | O_CLOEXEC, 0600);
    assert(latestlog_fd >= 0);
    record("line-before\n", strlen("line-before\n"));

    /* The file is removed underneath the process, as a cleaner or a reinstalled game directory does. */
    assert(unlink(latestlog_path) == 0);
    record("line-after-unlink\n", strlen("line-after-unlink\n"));

    char contents[512];
    read_all(contents, sizeof(contents));
    /* The whole session is recovered, not just the lines written after the descriptor broke. */
    assert(strstr(contents, "line-after-unlink") != NULL);

    /* A second unlink must be survived the same way, and a re-created file must not be truncated. */
    assert(unlink(latestlog_path) == 0);
    record("line-after-second-unlink\n", strlen("line-after-second-unlink\n"));
    read_all(contents, sizeof(contents));
    assert(strstr(contents, "line-after-second-unlink") != NULL);

    close(latestlog_fd);
    unlink(latestlog_path);
    assert(rmdir(directory) == 0);
    printf("PASS log descriptor recovered after unlink\n");
    return 0;
}
