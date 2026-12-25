#include <jni.h>
#include <android/log.h>
#include <stdbool.h>

#define LOG_TAG "MiAuto/Corner"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

JNIEXPORT jboolean JNICALL
Java_com_andrerinas_openheadunit_icoca_SurfaceCornerNative_setCornerRadius(
        JNIEnv *env, jobject thiz, jobject view, jfloat radius) {
    (void) thiz;
    if (view == NULL) return JNI_FALSE;

    jclass surface_view = (*env)->FindClass(env, "android/view/SurfaceView");
    if (surface_view == NULL) {
        (*env)->ExceptionClear(env);
        return JNI_FALSE;
    }

    // Android 12+ exposes SurfaceView.setCornerRadius(float), which rounds both the
    // child Surface and the rectangular hole punched in the parent window.
    jmethodID set_corner_radius = (*env)->GetMethodID(
            env, surface_view, "setCornerRadius", "(F)V");
    if (set_corner_radius != NULL) {
        (*env)->CallVoidMethod(env, view, set_corner_radius, radius);
        if (!(*env)->ExceptionCheck(env)) return JNI_TRUE;
        (*env)->ExceptionClear(env);
    } else {
        (*env)->ExceptionClear(env);
    }

    // JNI field access also works when reflection is blocked and still enables the
    // framework's own rounded hole-punch path on the next SurfaceView draw pass.
    jfieldID corner_radius = (*env)->GetFieldID(env, surface_view, "mCornerRadius", "F");
    if (corner_radius != NULL) {
        (*env)->SetFloatField(env, view, corner_radius, radius);
        if (!(*env)->ExceptionCheck(env)) {
            jclass view_class = (*env)->FindClass(env, "android/view/View");
            if (view_class != NULL) {
                jmethodID invalidate = (*env)->GetMethodID(env, view_class, "invalidate", "()V");
                if (invalidate != NULL) {
                    (*env)->CallVoidMethod(env, view, invalidate);
                }
            }
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            return JNI_TRUE;
        }
        (*env)->ExceptionClear(env);
    } else {
        (*env)->ExceptionClear(env);
    }

    LOGE("Unable to set SurfaceView corner radius=%f", radius);
    return JNI_FALSE;
}
