#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

// Use filesystem-encoded bytes. JNI modified UTF-8 cannot represent all filenames.
extern "C" JNIEXPORT jint JNICALL
Java_com_famicombro_pocketcommander_filesystem_NativePublish_renameExclusive(
        JNIEnv* env, jobject, jbyteArray from, jbyteArray to) {
    auto a = env->GetByteArrayElements(from, nullptr);
    if (!a) return ENOMEM;
    auto b = env->GetByteArrayElements(to, nullptr);
    int result = ENOMEM;
    if (b) {
        result = syscall(__NR_renameat2, AT_FDCWD, a, AT_FDCWD, b, 1 /* RENAME_NOREPLACE */)
                == 0 ? 0 : errno;
        env->ReleaseByteArrayElements(to, b, JNI_ABORT);
    }
    env->ReleaseByteArrayElements(from, a, JNI_ABORT);
    return result;
}
