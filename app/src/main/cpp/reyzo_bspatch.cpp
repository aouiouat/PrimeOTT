/*
 * REYZO Native Streaming BSDIFF40 Patcher (libreyzopatch.so)
 * - O(1) low-RAM streaming (~2 MB total memory on Android phones & TV sticks)
 * - Strictly bounds-checked against corrupt patches, overflows, and truncated streams
 * - Preserves bit-for-bit APK v1/v2/v3 signatures for exact SHA-256 verification
 */

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <vector>

#include "bzip2/bzlib.h"

#ifndef REYZO_BSPATCH_CLI_TEST
#include <jni.h>
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ReyzoBsPatch", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ReyzoBsPatch", __VA_ARGS__)
#else
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#define LOGI(...) do { fprintf(stdout, __VA_ARGS__); fprintf(stdout, "\n"); } while (0)
#endif

namespace {

constexpr size_t CHUNK_SIZE = 64 * 1024;
constexpr int64_t MAX_ALLOWED_APK_SIZE = 512LL * 1024LL * 1024LL; // 512 MB hard ceiling

int64_t offtin(const uint8_t* buf) {
    int64_t y = static_cast<int64_t>(buf[7] & 0x7F);
    y = y * 256 + buf[6];
    y = y * 256 + buf[5];
    y = y * 256 + buf[4];
    y = y * 256 + buf[3];
    y = y * 256 + buf[2];
    y = y * 256 + buf[1];
    y = y * 256 + buf[0];
    if (buf[7] & 0x80) y = -y;
    return y;
}

bool bzReadExact(BZFILE* bz, uint8_t* out, size_t len) {
    size_t total = 0;
    while (total < len) {
        int bzerr = BZ_OK;
        int want = static_cast<int>(std::min<size_t>(len - total, 1024 * 1024));
        int got = BZ2_bzRead(&bzerr, bz, out + total, want);
        if (got < 0 || (bzerr != BZ_OK && bzerr != BZ_STREAM_END)) {
            return false;
        }
        if (got == 0) {
            return false;
        }
        total += static_cast<size_t>(got);
    }
    return true;
}

int applyBsPatchInternal(const char* oldPath, const char* patchPath, const char* newPath) {
    if (!oldPath || !patchPath || !newPath) return -1;

    FILE* fHeader = fopen(patchPath, "rb");
    if (!fHeader) {
        LOGE("Cannot open patch file: %s", patchPath);
        return -2;
    }

    uint8_t header[32];
    if (fread(header, 1, 32, fHeader) != 32) {
        fclose(fHeader);
        LOGE("Corrupt patch: header shorter than 32 bytes");
        return -3;
    }
    fclose(fHeader);

    if (memcmp(header, "BSDIFF40", 8) != 0) {
        LOGE("Corrupt patch: invalid BSDIFF40 magic");
        return -4;
    }

    const int64_t bzctrlLen = offtin(header + 8);
    const int64_t bzdataLen = offtin(header + 16);
    const int64_t newSize = offtin(header + 24);

    if (bzctrlLen < 0 || bzdataLen < 0 || newSize <= 0 || newSize > MAX_ALLOWED_APK_SIZE) {
        LOGE("Corrupt patch header lengths: ctrl=%lld diff=%lld newSize=%lld",
             static_cast<long long>(bzctrlLen),
             static_cast<long long>(bzdataLen),
             static_cast<long long>(newSize));
        return -5;
    }

    FILE* fOld = fopen(oldPath, "rb");
    if (!fOld) {
        LOGE("Cannot open base APK: %s", oldPath);
        return -6;
    }
    if (fseeko(fOld, 0, SEEK_END) != 0) {
        fclose(fOld);
        return -7;
    }
    const int64_t oldSize = static_cast<int64_t>(ftello(fOld));
    if (oldSize <= 0 || oldSize > MAX_ALLOWED_APK_SIZE) {
        fclose(fOld);
        LOGE("Invalid base APK size: %lld", static_cast<long long>(oldSize));
        return -8;
    }

    FILE* fCtrl = fopen(patchPath, "rb");
    FILE* fDiff = fopen(patchPath, "rb");
    FILE* fExtra = fopen(patchPath, "rb");
    FILE* fOut = fopen(newPath, "wb");

    BZFILE* bzCtrl = nullptr;
    BZFILE* bzDiff = nullptr;
    BZFILE* bzExtra = nullptr;

    auto cleanup = [&]() {
        int bzerr = BZ_OK;
        if (bzCtrl) BZ2_bzReadClose(&bzerr, bzCtrl);
        if (bzDiff) BZ2_bzReadClose(&bzerr, bzDiff);
        if (bzExtra) BZ2_bzReadClose(&bzerr, bzExtra);
        if (fCtrl) fclose(fCtrl);
        if (fDiff) fclose(fDiff);
        if (fExtra) fclose(fExtra);
        if (fOld) fclose(fOld);
        if (fOut) fclose(fOut);
    };

    if (!fCtrl || !fDiff || !fExtra || !fOut) {
        cleanup();
        return -9;
    }

    if (fseeko(fCtrl, 32, SEEK_SET) != 0 ||
        fseeko(fDiff, 32 + bzctrlLen, SEEK_SET) != 0 ||
        fseeko(fExtra, 32 + bzctrlLen + bzdataLen, SEEK_SET) != 0) {
        cleanup();
        return -10;
    }

    int bzerr = BZ_OK;
    bzCtrl = BZ2_bzReadOpen(&bzerr, fCtrl, 0, 0, nullptr, 0);
    if (!bzCtrl || bzerr != BZ_OK) { cleanup(); return -11; }

    bzDiff = BZ2_bzReadOpen(&bzerr, fDiff, 0, 0, nullptr, 0);
    if (!bzDiff || bzerr != BZ_OK) { cleanup(); return -12; }

    bzExtra = BZ2_bzReadOpen(&bzerr, fExtra, 0, 0, nullptr, 0);
    if (!bzExtra || bzerr != BZ_OK) { cleanup(); return -13; }

    std::vector<uint8_t> diffBuf(CHUNK_SIZE);
    std::vector<uint8_t> oldBuf(CHUNK_SIZE);
    std::vector<uint8_t> extraBuf(CHUNK_SIZE);

    int64_t oldPos = 0;
    int64_t newPos = 0;

    while (newPos < newSize) {
        uint8_t ctrlRaw[24];
        if (!bzReadExact(bzCtrl, ctrlRaw, 24)) {
            LOGE("Unexpected EOF reading ctrl stream at newPos=%lld", static_cast<long long>(newPos));
            cleanup();
            return -14;
        }
        const int64_t addLen = offtin(ctrlRaw);
        const int64_t extraLen = offtin(ctrlRaw + 8);
        const int64_t seekOffset = offtin(ctrlRaw + 16);

        if (addLen < 0 || extraLen < 0 ||
            newPos + addLen > newSize ||
            newPos + addLen + extraLen > newSize) {
            LOGE("Bounds error in ctrl tuple: add=%lld extra=%lld newPos=%lld newSize=%lld",
                 static_cast<long long>(addLen), static_cast<long long>(extraLen),
                 static_cast<long long>(newPos), static_cast<long long>(newSize));
            cleanup();
            return -15;
        }

        // 1. Stream diff + old bytes
        int64_t remainingAdd = addLen;
        while (remainingAdd > 0) {
            const size_t step = static_cast<size_t>(std::min<int64_t>(remainingAdd, CHUNK_SIZE));
            if (!bzReadExact(bzDiff, diffBuf.data(), step)) {
                cleanup();
                return -16;
            }

            // Fill oldBuf with zeros for out-of-range old positions, and real bytes for in-range slice
            std::fill_n(oldBuf.data(), step, static_cast<uint8_t>(0));
            const int64_t sliceStart = std::max<int64_t>(0, oldPos);
            const int64_t sliceEnd = std::min<int64_t>(oldSize, oldPos + static_cast<int64_t>(step));
            if (sliceStart < sliceEnd) {
                const size_t dstOffset = static_cast<size_t>(sliceStart - oldPos);
                const size_t readCount = static_cast<size_t>(sliceEnd - sliceStart);
                if (fseeko(fOld, static_cast<off_t>(sliceStart), SEEK_SET) != 0 ||
                    fread(oldBuf.data() + dstOffset, 1, readCount, fOld) != readCount) {
                    cleanup();
                    return -17;
                }
            }

            for (size_t i = 0; i < step; ++i) {
                diffBuf[i] = static_cast<uint8_t>(diffBuf[i] + oldBuf[i]);
            }

            if (fwrite(diffBuf.data(), 1, step, fOut) != step) {
                cleanup();
                return -18;
            }

            oldPos += static_cast<int64_t>(step);
            newPos += static_cast<int64_t>(step);
            remainingAdd -= static_cast<int64_t>(step);
        }

        // 2. Stream extra literal bytes
        int64_t remainingExtra = extraLen;
        while (remainingExtra > 0) {
            const size_t step = static_cast<size_t>(std::min<int64_t>(remainingExtra, CHUNK_SIZE));
            if (!bzReadExact(bzExtra, extraBuf.data(), step)) {
                cleanup();
                return -19;
            }
            if (fwrite(extraBuf.data(), 1, step, fOut) != step) {
                cleanup();
                return -20;
            }
            newPos += static_cast<int64_t>(step);
            remainingExtra -= static_cast<int64_t>(step);
        }

        oldPos += seekOffset;
    }

    if (fflush(fOut) != 0) {
        cleanup();
        return -21;
    }

    cleanup();
    LOGI("Delta patch applied successfully (%lld bytes)", static_cast<long long>(newSize));
    return 0;
}

} // namespace

#ifndef REYZO_BSPATCH_CLI_TEST
extern "C" JNIEXPORT jint JNICALL
Java_com_primeott_app_presentation_common_DeltaPatchEngine_nativeApplyBsPatch(
    JNIEnv* env,
    jclass /* clazz */,
    jstring jOldPath,
    jstring jPatchPath,
    jstring jNewPath
) {
    if (!jOldPath || !jPatchPath || !jNewPath) return -1;
    const char* oldPath = env->GetStringUTFChars(jOldPath, nullptr);
    const char* patchPath = env->GetStringUTFChars(jPatchPath, nullptr);
    const char* newPath = env->GetStringUTFChars(jNewPath, nullptr);

    int rc = applyBsPatchInternal(oldPath, patchPath, newPath);

    env->ReleaseStringUTFChars(jOldPath, oldPath);
    env->ReleaseStringUTFChars(jPatchPath, patchPath);
    env->ReleaseStringUTFChars(jNewPath, newPath);
    return static_cast<jint>(rc);
}
#else
int main(int argc, char** argv) {
    if (argc != 4) {
        fprintf(stderr, "Usage: %s oldfile patchfile newfile\n", argv[0]);
        return 2;
    }
    int rc = applyBsPatchInternal(argv[1], argv[2], argv[3]);
    if (rc != 0) {
        fprintf(stderr, "Patch failed with rc=%d\n", rc);
        return 1;
    }
    return 0;
}
#endif
