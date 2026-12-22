/*
UnRAR source code may be used in any software to handle
      RAR archives without limitations free of charge, but cannot be
      used to develop RAR (WinRAR) compatible archiver and to
      re-create RAR compression algorithm, which is proprietary.
      Distribution of modified UnRAR source code in separate form
      or as a part of other software is permitted, provided that
      full text of this paragraph, starting from "UnRAR source code"
      words, is included in license, or in documentation if license
      is not available, and in source code comments of resulting package.
*/
#include <jni.h>
#include <cstdint>
#include <cstring>
#include <cwchar>
#ifdef _WIN32
#include <windows.h>
#else
#define _UNIX
#endif
#include "dll.hpp"

#define API(name) Java_com_famicombro_pocketcommander_filesystem_RarNative_##name

namespace {
struct Receiver {
    JNIEnv* env;
    jobject sink;
    jmethodID write;
    jbyteArray buffer;
    jlong remaining;
};

constexpr int chunk = 65536;
int CALLBACK receive(UINT event, LPARAM user, LPARAM address, LPARAM size) {
    // Refuse passwords, volume changes and large dictionary requests.
    if (event != UCM_PROCESSDATA || !user) return -1;
    auto& out = *reinterpret_cast<Receiver*>(user);
    if (size < 0 || size > out.remaining || out.env->ExceptionCheck()) return -1;
    out.remaining -= size;
    auto data = reinterpret_cast<const jbyte*>(address);
    while (size > 0) {
        const jint n = size > chunk ? chunk : static_cast<jint>(size);
        out.env->SetByteArrayRegion(out.buffer, 0, n, data);
        if (out.env->ExceptionCheck()) return -1;
        out.env->CallVoidMethod(out.sink, out.write, out.buffer, 0, n);
        if (out.env->ExceptionCheck()) return -1;
        data += n;
        size -= n;
    }
    return 1;
}

void invalid(JNIEnv* env) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), "RAR");
}
}

extern "C" JNIEXPORT jlong JNICALL API(open)(JNIEnv* env, jobject, jstring path, jboolean list, jlongArray flags) {
    RAROpenArchiveDataEx info{};
    info.OpenMode = list ? RAR_OM_LIST_INCSPLIT : RAR_OM_EXTRACT;
    info.Callback = receive;
#ifdef _WIN32
    wchar_t file[32768]{};
    const int len = env->GetStringLength(path);
    if (len >= 32768) return 0;
    env->GetStringRegion(path, 0, len, reinterpret_cast<jchar*>(file));
    info.ArcNameW = file;
#else
    info.ArcName = const_cast<char*>(env->GetStringUTFChars(path, nullptr));
    if (!info.ArcName) return 0;
#endif
    HANDLE handle = RAROpenArchiveEx(&info);
#ifndef _WIN32
    env->ReleaseStringUTFChars(path, info.ArcName);
#endif
    if (!handle) return 0;
    if (info.OpenResult || (info.Flags & (ROADF_VOLUME | ROADF_ENCHEADERS))) {
        RARCloseArchive(handle);
        return 0;
    }
    const jlong solid = (info.Flags & ROADF_SOLID) != 0;
    env->SetLongArrayRegion(flags, 0, 1, &solid);
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jstring JNICALL API(next)(JNIEnv* env, jobject, jlong id, jlongArray meta) {
    RARHeaderDataEx h{};
    wchar_t name[4098]{};
    h.FileNameEx = name;
    h.FileNameExSize = 4098;
    const int code = RARReadHeaderEx(reinterpret_cast<HANDLE>(id), &h);
    if (code == ERAR_END_ARCHIVE) return nullptr;
    if (code || (h.Flags & (RHDF_SPLITBEFORE | RHDF_SPLITAFTER | RHDF_ENCRYPTED)) ||
        h.RedirType || h.DictSize > 65536 || h.UnpSizeHigh > 0x7fffffff ||
        !name[0] || wcslen(name) > 4096 || env->GetArrayLength(meta) < 3) {
        invalid(env);
        return nullptr;
    }
    const uint64_t time = (uint64_t(h.MtimeHigh) << 32) | h.MtimeLow;
    jlong fields[] = {(jlong(h.UnpSizeHigh) << 32) | h.UnpSize,
                      h.Flags & RHDF_DIRECTORY ? 1LL : 0LL,
                      jlong(time / 10000) - 11644473600000LL};
    env->SetLongArrayRegion(meta, 0, 3, fields);
    jchar text[8192];
    int length = 0;
    for (auto p = name; *p; ++p) {
        uint32_t c = *p;
        if (c == 92) c = '/';
        if (c > 0x10ffff) { invalid(env); return nullptr; }
        if (c > 0xffff) {
            c -= 0x10000;
            text[length++] = 0xd800 + (c >> 10);
            c = 0xdc00 + (c & 1023);
        }
        text[length++] = static_cast<jchar>(c);
    }
    return env->NewString(text, length);
}

extern "C" JNIEXPORT jboolean JNICALL API(process)(JNIEnv* env, jobject, jlong id, jobject sink, jlong size) {
    HANDLE arc = reinterpret_cast<HANDLE>(id);
    if (!sink) return RARProcessFile(arc, RAR_SKIP, nullptr, nullptr) == ERAR_SUCCESS;
    auto write = env->GetMethodID(env->GetObjectClass(sink), "write", "([BII)V");
    if (!write) return false;
    Receiver out{env, sink, write, env->NewByteArray(chunk), size};
    if (!out.buffer) return false;
    RARSetCallback(arc, receive, reinterpret_cast<LPARAM>(&out));
    // Test mode verifies hashes and only delivers bytes to our stream. Never extract paths.
    const int code = RARProcessFile(arc, RAR_TEST, nullptr, nullptr);
    RARSetCallback(arc, receive, 0);
    return code == ERAR_SUCCESS && out.remaining == 0 && !env->ExceptionCheck();
}

extern "C" JNIEXPORT void JNICALL API(close)(JNIEnv*, jobject, jlong id) {
    RARCloseArchive(reinterpret_cast<HANDLE>(id));
}
