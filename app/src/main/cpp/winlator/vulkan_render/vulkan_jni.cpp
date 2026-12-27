#include <jni.h>
#include <android/native_window_jni.h>
#include "VulkanRendererContext.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeInit(
    JNIEnv* env, jobject, jobject surface, jint w, jint h,
    jstring jDriverPath, jstring jLibraryName, jstring jNativeLibDir)
{
    ANativeWindow* win = ANativeWindow_fromSurface(env, surface);
    if (!win) return 0;
    // Рендеринг всегда через системный Vulkan loader — adrenotools
    // используется ТОЛЬКО для GPUInformation (расширения, версия, вендор)
    try { return reinterpret_cast<jlong>(new VulkanRendererContext(win, w, h, nullptr)); }
    catch (...) {
        ANativeWindow_release(win);
        return 0;
    }
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeResize(JNIEnv*, jobject, jlong h, jint w, jint ht) {
    auto* r=reinterpret_cast<VulkanRendererContext*>(h); if (r) r->onSurfaceResized(w,ht);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeDestroy(JNIEnv*, jobject, jlong h) {
    delete reinterpret_cast<VulkanRendererContext*>(h);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeUpdateWindowContent(
    JNIEnv* env, jobject, jlong handle, jlong id, jobject buf, jshort w, jshort h, jshort stride, jint x, jint y)
{
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r||!buf) return;
    void* px=env->GetDirectBufferAddress(buf);
    if (px && env->GetDirectBufferCapacity(buf)>=(jlong)w*h*4)
        r->updateWindowContent(id,px,w,h,stride,x,y);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeUpdateWindowContentAHB(
    JNIEnv*, jobject, jlong handle, jlong id, jlong ahbPtr, jshort w, jshort h, jint x, jint y)
{
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle);
    if (r&&ahbPtr) r->updateWindowContentAHB(id,reinterpret_cast<AHardwareBuffer*>(ahbPtr),w,h,x,y);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetTransform(
    JNIEnv*, jobject, jlong handle, jfloat ox, jfloat oy, jfloat sx, jfloat sy)
{
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle); if (r) r->setTransform(ox,oy,sx,sy);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetPointerPos(JNIEnv*, jobject, jlong handle, jshort x, jshort y) {
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle); if (r) r->updatePointerPosition(x,y);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetCursorVisible(JNIEnv*, jobject, jlong handle, jboolean v) {
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle); if (r) r->setCursorVisible(v);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeUpdateCursorImage(
    JNIEnv* env, jobject, jlong handle, jobject buf, jshort w, jshort h, jshort hotX, jshort hotY)
{
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r||!buf) return;
    void* px=env->GetDirectBufferAddress(buf);
    if (px && env->GetDirectBufferCapacity(buf)>=(jlong)w*h*4)
        r->updateCursorImage(px,w,h,hotX,hotY);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetRenderList(
    JNIEnv* env, jobject, jlong handle, jlongArray jids, jintArray jxs, jintArray jys, jint count)
{
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r||count<=0) return;

    jlong* ids=(jlong*)env->GetPrimitiveArrayCritical(jids,nullptr);
    jint*  xs =(jint*) env->GetPrimitiveArrayCritical(jxs, nullptr);
    jint*  ys =(jint*) env->GetPrimitiveArrayCritical(jys, nullptr);
    r->setRenderList(reinterpret_cast<const int64_t*>(ids),xs,ys,count);
    env->ReleasePrimitiveArrayCritical(jys, ys,  JNI_ABORT);
    env->ReleasePrimitiveArrayCritical(jxs, xs,  JNI_ABORT);
    env->ReleasePrimitiveArrayCritical(jids,ids, JNI_ABORT);
}
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeRemoveWindow(JNIEnv*, jobject, jlong handle, jlong id) {
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle); if (r) r->removeWindow(id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeInitScanout(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->initScanout();
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeDestroyScanout(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->destroyScanout();
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetScanoutDisabled(JNIEnv*, jobject, jlong handle, jboolean disabled) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setScanoutDisabled(disabled == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeScanoutSetBuffer(
    JNIEnv*, jobject, jlong handle, jlong ahbPtr, jint x, jint y, jint w, jint h, jint fenceFd)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r && ahbPtr) r->scanoutSetBuffer(reinterpret_cast<AHardwareBuffer*>(ahbPtr), x, y, w, h, (int)fenceFd);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeScanoutSetCursorImage(
    JNIEnv* env, jobject, jlong handle, jobject buf, jshort w, jshort h, jshort stride)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r || !buf) return;
    void* px = env->GetDirectBufferAddress(buf);
    if (px && env->GetDirectBufferCapacity(buf) >= (jlong)w*h*4)
        r->scanoutSetCursorImage(px, w, h, stride);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeScanoutSetCursorPos(
    JNIEnv*, jobject, jlong handle, jshort x, jshort y, jshort hotX, jshort hotY)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->scanoutSetCursorPos(x, y, hotX, hotY);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeIsScanoutActive(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    return r ? (jboolean)r->scanoutActive.load() : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeScanoutSetDst(
    JNIEnv*, jobject, jlong handle, jint x, jint y, jint w, jint h)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->scanoutSetDst(x, y, w, h);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetScanoutWindow(
    JNIEnv* env, jobject, jlong handle, jobject gameSurface, jobject cursorSurface)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return;
    ANativeWindow* gw = ANativeWindow_fromSurface(env, gameSurface);
    ANativeWindow* cw = ANativeWindow_fromSurface(env, cursorSurface);
    if (!gw || !cw) {
        if (gw) ANativeWindow_release(gw);
        if (cw) ANativeWindow_release(cw);
        r->initScanout();
        return;
    }
    r->initScanoutFromWindows(gw, cw);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetVerboseLog(JNIEnv*, jobject, jlong handle, jboolean v) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setVerboseLog((bool)v);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeDumpRendererInfo(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->dumpRendererInfo();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeIsGameFrameDelivered(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    return r ? (jboolean)r->gameFrameDelivered.load() : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFilterMode(JNIEnv*, jobject, jlong handle, jint mode) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFilterMode((int)mode);
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeBenchmarkGpu(JNIEnv* env,jobject,jlong handle,jboolean enabled) {
    auto values=reinterpret_cast<VulkanRendererContext*>(handle)->benchmarkStats(enabled);
    auto result=env->NewDoubleArray(values.size());
    if (result) env->SetDoubleArrayRegion(result,0,values.size(),values.data());
    return result;
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeBenchmarkDevice(JNIEnv* env,jobject,jlong handle) {
    return env->NewStringUTF(reinterpret_cast<VulkanRendererContext*>(handle)->benchmarkDevice.c_str());
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSpatialStatus(JNIEnv* env, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return nullptr;
    auto status = r->spatialStatus();
    auto result = env->NewIntArray(status.size());
    if (result) env->SetIntArrayRegion(result, 0, status.size(), status.data());
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetSpatialUpscaler(JNIEnv*, jobject, jlong handle, jint mode, jint sharpness) {
    auto* r=reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setSpatialUpscaler(mode, sharpness);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetSwapRB(JNIEnv*, jobject, jlong handle, jboolean enabled) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setSwapRB(enabled == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetPresentMode(JNIEnv*, jobject, jlong handle, jint mode) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setPresentMode((VkPresentModeKHR)mode);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeGetSupportedPresentModes(JNIEnv* env, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return env->NewIntArray(0);
    auto modes = r->getSupportedPresentModes();
    jintArray arr = env->NewIntArray((jsize)modes.size());
    if (!modes.empty()) env->SetIntArrayRegion(arr,0,(jsize)modes.size(),modes.data());
    return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeDetachSurface(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->detachSurface();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeReattachSurface(JNIEnv* env, jobject, jlong handle, jobject surface) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r || !surface) return JNI_FALSE;
    ANativeWindow* win = ANativeWindow_fromSurface(env, surface);
    if (!win) return JNI_FALSE;
    bool ok = r->reattachSurface(win);
    if (ok && r->scanoutActive.load()) {
        r->destroyScanout();
    }
    return (jboolean)ok;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetEffects(
    JNIEnv* env, jobject, jlong handle, jintArray jtypes, jfloatArray jparams, jint count)
{
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r || count <= 0) { if (r) r->clearEffects(); return; }

    jint* types = (jint*)env->GetPrimitiveArrayCritical(jtypes, nullptr);
    jfloat* params = (jfloat*)env->GetPrimitiveArrayCritical(jparams, nullptr);

    std::vector<EffectEntry> entries(count);
    for (int i = 0; i < count; i++) {
        entries[i].type = (EffectType)types[i];
        memcpy(entries[i].params, params + i * 8, sizeof(float) * 8);
    }

    env->ReleasePrimitiveArrayCritical(jparams, params, JNI_ABORT);
    env->ReleasePrimitiveArrayCritical(jtypes, types, JNI_ABORT);

    r->setEffects(entries.data(), count);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeClearEffects(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->clearEffects();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeHasEffects(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    return r ? (jboolean)r->hasEffects() : JNI_FALSE;
}

// --- Native LSFG frame generation (host-side, ported from Bannerlator) ---
extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeLsfgSupported(JNIEnv*, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    return (jboolean)(r && r->lsfgCaps().supported());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeLsfgCapsReason(JNIEnv* env, jobject, jlong handle) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return nullptr;
    return env->NewStringUTF(r->lsfgCaps().reason);
}

// --- Engine selection: 0 off, 1 cronyfg, 2 lsfg-native ---
extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFrameGenEngine(
        JNIEnv*, jobject, jlong handle, jint kind) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFrameGenEngine((int)kind);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeFrameGenSupported(
        JNIEnv*, jobject, jlong handle, jint kind) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    return (jboolean)(r && r->frameGenSupported((int)kind));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeFrameGenSupportReason(
        JNIEnv* env, jobject, jlong handle, jint kind) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return nullptr;
    return env->NewStringUTF(r->frameGenSupportReason((int)kind));
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFrameGenArmed(
        JNIEnv*, jobject, jlong handle, jboolean armed, jint multiplier) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFrameGenArmed(armed == JNI_TRUE, (int)multiplier);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetLsfgCachePath(
        JNIEnv* env, jobject, jlong handle, jstring path) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (!r) return;
    if (!path) { r->setLsfgCachePath(nullptr); return; }
    const char* chars = env->GetStringUTFChars(path, nullptr);
    r->setLsfgCachePath(chars);
    if (chars) env->ReleaseStringUTFChars(path, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFrameGenTuning(
        JNIEnv*, jobject, jlong handle, jfloat flowScale, jfloat refreshHz, jint quality) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFrameGenTuning((float)flowScale, (float)refreshHz, (int)quality);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFrameGenWfgFlowMinSide(
        JNIEnv*, jobject, jlong handle, jint flowMinSide) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFrameGenWfgFlowMinSide((uint32_t)flowMinSide);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeSetFrameGenTargetRate(
        JNIEnv*, jobject, jlong handle, jint targetRate) {
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->setFrameGenTargetRate((uint32_t)(targetRate > 0 ? targetRate : 0));
}

// Live telemetry: {accepted, planned, sourceFps, presentedFps, thermal, chainMsPerGen, flowShort}
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_winlator_cmod_renderer_VulkanRenderer_nativeFrameGenStats(
        JNIEnv* env, jobject, jlong handle) {
    float stats[7] = {0.f, 0.f, 0.f, 0.f, -1.f, -1.f, 0.f};
    auto* r = reinterpret_cast<VulkanRendererContext*>(handle);
    if (r) r->frameGenStats(stats);
    jfloatArray arr = env->NewFloatArray(7);
    if (arr) env->SetFloatArrayRegion(arr, 0, 7, stats);
    return arr;
}
