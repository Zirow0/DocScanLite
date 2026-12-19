#include "docscan_grabcut.h"

#include <jni.h>
#include <vector>

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_docscanlite_imageprocessing_detector_NativeGrabCutBridge_nativeDetectCurvedBounds(
    JNIEnv* env,
    jobject /* thiz */,
    jintArray argbPixels,
    jint width,
    jint height,
    jint maxDim,
    jint iterations
) {
    if (!argbPixels || width < 16 || height < 16) return nullptr;

    const jsize count = env->GetArrayLength(argbPixels);
    const jsize expected = static_cast<jsize>(width) * static_cast<jsize>(height);
    if (count < expected) return nullptr;

    jint* src = env->GetIntArrayElements(argbPixels, nullptr);
    if (!src) return nullptr;

    std::vector<uint8_t> rgb(static_cast<size_t>(expected) * 3);
    for (jsize i = 0; i < expected; ++i) {
        const uint32_t p = static_cast<uint32_t>(src[i]);
        rgb[static_cast<size_t>(i) * 3 + 0] = static_cast<uint8_t>((p >> 16) & 0xFFu);
        rgb[static_cast<size_t>(i) * 3 + 1] = static_cast<uint8_t>((p >> 8) & 0xFFu);
        rgb[static_cast<size_t>(i) * 3 + 2] = static_cast<uint8_t>(p & 0xFFu);
    }
    env->ReleaseIntArrayElements(argbPixels, src, JNI_ABORT);

    float bounds24[24]{};
    float confidence = 0.f;
    const int rc = docscan_detect_curved_rgb(
        rgb.data(),
        static_cast<int>(width),
        static_cast<int>(height),
        static_cast<int>(maxDim),
        static_cast<int>(iterations),
        bounds24,
        &confidence,
        nullptr,
        nullptr,
        nullptr
    );
    if (rc != 0) return nullptr;

    // Pack 24 boundary floats + 1 confidence float = 25 floats
    jfloat out[25];
    for (int i = 0; i < 24; ++i) out[i] = bounds24[i];
    out[24] = confidence;

    jfloatArray result = env->NewFloatArray(25);
    if (!result) return nullptr;
    env->SetFloatArrayRegion(result, 0, 25, out);
    return result;
}
