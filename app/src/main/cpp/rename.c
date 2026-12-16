#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <linux/fs.h>
#include <stdbool.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/vfs.h>
#include <time.h>
#include <unistd.h>

static bool valid_name(const char *name) {
    return *name && strcmp(name, ".") != 0 && strcmp(name, "..") != 0 && !strchr(name, '/');
}

static bool copy_bytes(JNIEnv *env, jbyteArray input, char *output, size_t capacity) {
    jsize length = (*env)->GetArrayLength(env, input);
    if (length <= 0 || (size_t)length >= capacity) return false;
    (*env)->GetByteArrayRegion(env, input, 0, length, (jbyte *)output);
    output[length] = '\0';
    return !(*env)->ExceptionCheck(env) && memchr(output, '\0', length) == NULL;
}

static int open_parent(char *path) {
    if (*path != '/') {
        errno = EINVAL;
        return -1;
    }
    const int flags = O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC;
    int fd = open("/", flags);
    for (char *name = path + 1; fd >= 0 && *name;) {
        char *end = strchr(name, '/');
        if (end) *end = '\0';
        int child = -1;
        if (valid_name(name)) child = openat(fd, name, flags);
        else errno = EINVAL;
        int error = errno;
        close(fd);
        errno = error;
        fd = child;
        if (!end) break;
        name = end + 1;
    }
    return fd;
}

static bool matches(const struct stat *info, const jlong *expected) {
    return (jlong)info->st_dev == expected[0] && (jlong)info->st_ino == expected[1];
}

JNIEXPORT jint JNICALL
Java_com_famicombro_pocketcommander_filesystem_NativeRename_statNoFollow(
        JNIEnv *env, jobject self, jbyteArray input, jlongArray output) {
    (void)self;
    char path[PATH_MAX];
    if (!copy_bytes(env, input, path, sizeof(path)) ||
            (*env)->GetArrayLength(env, output) != 8) return ENAMETOOLONG;
    struct stat info;
    if (lstat(path, &info) < 0) return errno;
    jlong stamp[] = {(jlong)info.st_dev, (jlong)info.st_ino, info.st_mode & S_IFMT, info.st_size,
        info.st_mtim.tv_sec, info.st_mtim.tv_nsec, info.st_ctim.tv_sec, info.st_ctim.tv_nsec};
    (*env)->SetLongArrayRegion(env, output, 0, 8, stamp);
    return 0;
}

// Positive errors come from renameat2 (or an unavailable symbol). Negative errors reject validation.
enum rename_stage {
    ARGUMENTS, FROM_PARENT, TO_PARENT, SOURCE_OPEN, SYMBOL, FROM_IDENTITY, TO_IDENTITY,
    SOURCE_IDENTITY, SOURCE_ENTRY, SYSCALL, DESTINATION_ENTRY, COMPLETE
};

static void stage(jlong *trace, enum rename_stage value) {
    if (trace) trace[0] = value;
}

static int rename_checked(int source_fd, int from_fd, const char *from, int to_fd, const char *to,
                          const jlong *expected, jlong *trace) {
    stage(trace, SYMBOL);
    int (*rename_no_replace)(int, const char *, int, const char *, unsigned int) =
            (int (*)(int, const char *, int, const char *, unsigned int))dlsym(RTLD_DEFAULT, "renameat2");
    if (!rename_no_replace) return ENOSYS;
    struct stat info;
    stage(trace, FROM_IDENTITY);
    if (fstat(from_fd, &info) < 0) return -errno;
    if (!matches(&info, expected)) return -ESTALE;
    stage(trace, TO_IDENTITY);
    if (fstat(to_fd, &info) < 0) return -errno;
    if (!matches(&info, expected + 2)) return -ESTALE;
    stage(trace, SOURCE_IDENTITY);
    if (fstat(source_fd, &info) < 0) return -errno;
    if (!matches(&info, expected + 4)) return -ESTALE;
    stage(trace, SOURCE_ENTRY);
    if (fstatat(from_fd, from, &info, AT_SYMLINK_NOFOLLOW) < 0) return -errno;
    if (!matches(&info, expected + 4) || (info.st_mode & S_IFMT) != expected[6] ||
            (!S_ISREG(info.st_mode) && !S_ISDIR(info.st_mode))) return -ESTALE;
    stage(trace, SYSCALL);
    struct timespec start, end;
    bool timed = trace && clock_gettime(CLOCK_MONOTONIC, &start) == 0;
    int status = rename_no_replace(from_fd, from, to_fd, to, RENAME_NOREPLACE);
    int error = status < 0 ? errno : 0;
    if (trace) {
        trace[1] = status;
        trace[2] = error;
        if (timed && clock_gettime(CLOCK_MONOTONIC, &end) == 0) {
            trace[3] = (end.tv_sec - (jlong)start.tv_sec) * 1000000000 + end.tv_nsec - start.tv_nsec;
        }
    }
    if (status < 0) return error;
    // A changed result is ambiguous. Never classify it as a retryable syscall error.
    stage(trace, DESTINATION_ENTRY);
    if (fstatat(to_fd, to, &info, AT_SYMLINK_NOFOLLOW) < 0 ||
            !matches(&info, expected + 4) || (info.st_mode & S_IFMT) != expected[6]) return -ESTALE;
    stage(trace, COMPLETE);
    return 0;
}

static jint rename_no_replace(JNIEnv *env, jbyteArray from_parent, jbyteArray from_name,
        jbyteArray to_parent, jbyteArray to_name, jlongArray identity, jlong *trace) {
    stage(trace, ARGUMENTS);
    char from_path[PATH_MAX], to_path[PATH_MAX], from[NAME_MAX + 1], to[NAME_MAX + 1];
    if (!copy_bytes(env, from_parent, from_path, sizeof(from_path)) ||
            !copy_bytes(env, to_parent, to_path, sizeof(to_path)) ||
            !copy_bytes(env, from_name, from, sizeof(from)) || !valid_name(from) ||
            !copy_bytes(env, to_name, to, sizeof(to)) || !valid_name(to) ||
            (*env)->GetArrayLength(env, identity) != 7) return -EINVAL;
    jlong expected[7];
    (*env)->GetLongArrayRegion(env, identity, 0, 7, expected);
    if ((*env)->ExceptionCheck(env)) return -EINVAL;
    stage(trace, FROM_PARENT);
    int from_fd = open_parent(from_path);
    if (from_fd < 0) return -errno;
    stage(trace, TO_PARENT);
    int to_fd = open_parent(to_path);
    int result;
    if (to_fd < 0) {
        result = -errno;
    } else {
        // Pin the original inode so it cannot be recycled during validation.
        stage(trace, SOURCE_OPEN);
        int source_fd = openat(from_fd, from, O_PATH | O_NOFOLLOW | O_CLOEXEC);
        result = source_fd < 0 ? -errno : rename_checked(source_fd, from_fd, from, to_fd, to, expected, trace);
        if (source_fd >= 0) close(source_fd);
        close(to_fd);
    }
    close(from_fd);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_famicombro_pocketcommander_filesystem_NativeRename_renameNoReplace(
        JNIEnv *env, jobject self, jbyteArray from_parent, jbyteArray from_name,
        jbyteArray to_parent, jbyteArray to_name, jlongArray identity) {
    (void)self;
    return rename_no_replace(env, from_parent, from_name, to_parent, to_name, identity, NULL);
}

JNIEXPORT jint JNICALL
Java_com_famicombro_pocketcommander_filesystem_NativeRename_traceNoReplace(
        JNIEnv *env, jobject self, jbyteArray from_parent, jbyteArray from_name,
        jbyteArray to_parent, jbyteArray to_name, jlongArray identity, jlongArray output) {
    (void)self;
    if ((*env)->GetArrayLength(env, output) != 4) return -EINVAL;
    jlong trace[4] = {ARGUMENTS, -2, 0, -1};
    int result = rename_no_replace(env, from_parent, from_name, to_parent, to_name, identity, trace);
    (*env)->SetLongArrayRegion(env, output, 0, 4, trace);
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_famicombro_pocketcommander_filesystem_NativeRename_fileSystemMagic(
        JNIEnv *env, jobject self, jbyteArray input) {
    (void)self;
    char path[PATH_MAX];
    if (!copy_bytes(env, input, path, sizeof(path))) return -EINVAL;
    struct statfs info;
    if (statfs(path, &info) < 0) return -errno;
    return (unsigned int)info.f_type;
}
