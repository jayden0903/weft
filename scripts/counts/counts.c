// What a thread has done so far, by kind of core: for -Dweft.counts, see weft.Counts. macOS on Apple processors, no rights needed.
//   clang -O2 -dynamiclib -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" -o counts.dylib counts.c
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>

extern int thread_selfcounts(int type, void *buffer, size_t bytes);

struct level { uint64_t instructions, cycles, user, system; };

JNIEXPORT jlong JNICALL Java_weft_Counts_address(JNIEnv *env, jclass type, jobject buffer) {
    return (jlong)(intptr_t)(*env)->GetDirectBufferAddress(env, buffer);
}

// two kinds of cores, the faster one first. Times are in ticks of the clock of the machine
JNIEXPORT jint JNICALL Java_weft_Counts_read(JNIEnv *env, jclass type, jlong address) {
    return thread_selfcounts(4, (void *)(intptr_t)address, 2 * sizeof(struct level));
}

// the calling thread wants the fast cores, as far as macOS lets anybody say that
JNIEXPORT jint JNICALL Java_weft_Counts_prefer(JNIEnv *env, jclass type) {
    return pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0);
}
