// JNI entry point for the embedded Node.js runtime.
//
// nodejs-mobile ships `libnode.so`, which exports the same `node::Start` the
// `node` binary calls. Starting the runtime is therefore one call on a
// background thread; everything else — opening the database, booting the
// Next.js server — is JavaScript, in `mobile/runtime/start.mjs`.
//
// Two things come back out of that thread:
//
//   1. Every stdout/stderr line is forwarded to logcat, so a phone-side failure
//      is diagnosable without a debugger. The app process has no controlling
//      terminal; without this the server's output is discarded.
//
//   2. Lines the app should *show the user* are also handed to Java through a
//      callback. The first launch unpacks ~20k files and then boots a Next.js
//      server, which takes tens of seconds on a phone — long enough that a
//      static "starting…" reads as a hang. The Node side emits `OPENMAIC_STATUS`
//      markers for each phase and the activity renders them.
#include <jni.h>
#include <pthread.h>
#include <unistd.h>
#include <android/log.h>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <cerrno>
#include <mutex>
#include <atomic>

#include "node.h"

#define LOG_TAG "COGNARANode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

/** The prefix the Node side puts on lines meant for the splash screen. */
constexpr const char* kStatusPrefix = "OPENMAIC_STATUS ";

/**
 * Java side of the status channel.
 *
 * `gJavaVm` is needed because the Node runtime runs on a thread this library
 * created; attaching it to the JVM is the only way to call back into Java from
 * there. The class and method are cached once, since `FindClass` on an
 * arbitrary thread uses the system class loader and would not see app classes.
 */
struct StatusSink {
  JavaVM* vm = nullptr;
  jobject callback = nullptr;   // global ref to the listener
  jmethodID method = nullptr;   // void onStatus(String)
};

StatusSink gStatus;
/** Guards every read/write of gStatus: setStatusListener runs on the UI
 * thread while publishStatus runs on the log-reader thread, and deleting the
 * global ref under an in-flight call is a use-after-free. */
std::mutex gStatusMutex;
/** node::Start runs once per process; a second start is refused here too. */
std::atomic<bool> gNodeStarted{false};

/** Cached at load time from JNI_OnLoad, which runs on a Java thread. */
JavaVM* gCachedVm = nullptr;
jclass gActivityClass = nullptr;

/**
 * Hand one status line to Java.
 *
 * Attaches the calling thread if needed and detaches it again, so a long-lived
 * Node thread does not leak a JNI attachment. Any failure is swallowed: a UI
 * update must never take down the server.
 */
void publishStatus(const std::string& message) {
  // Hold the lock for the whole call: the callback global ref must not be
  // deleted by setStatusListener while this thread is calling through it.
  std::lock_guard<std::mutex> lock(gStatusMutex);
  if (gStatus.vm == nullptr || gStatus.callback == nullptr || gStatus.method == nullptr) {
    return;
  }
  JNIEnv* env = nullptr;
  bool detach = false;
  const jint state = gStatus.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
  if (state == JNI_EDETACHED) {
    if (gStatus.vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
    detach = true;
  } else if (state != JNI_OK || env == nullptr) {
    return;
  }
  jstring text = env->NewStringUTF(message.c_str());
  if (text != nullptr) {
    env->CallVoidMethod(gStatus.callback, gStatus.method, text);
    env->DeleteLocalRef(text);
  }
  // A pending exception (NewStringUTF failing, or the Java side) would abort
  // the next JNI call; clear it either way.
  if (env->ExceptionCheck()) env->ExceptionClear();
  if (detach) gStatus.vm->DetachCurrentThread();
}

/**
 * The reader end of the stdout pipe, drained by a dedicated thread.
 *
 * Node writes in whatever chunk size it likes and a line can arrive split
 * across reads, so lines are assembled in `pending` and flushed on newline.
 */
struct LogPipe {
  int readFd = -1;
  std::string pending;
};

void* drainLogPipe(void* arg) {
  LogPipe* pipe = static_cast<LogPipe*>(arg);
  char buffer[4096];
  for (;;) {
    ssize_t count = read(pipe->readFd, buffer, sizeof(buffer));
    if (count < 0 && errno == EINTR) continue;
    if (count <= 0) break;
    pipe->pending.append(buffer, static_cast<size_t>(count));
    // A line with no newline must not grow without bound (runaway logging
    // would OOM the process); flush the chunk as its own line.
    if (pipe->pending.size() > 64 * 1024) {
      __android_log_write(ANDROID_LOG_INFO, LOG_TAG, pipe->pending.c_str());
      pipe->pending.clear();
    }
    size_t newline;
    while ((newline = pipe->pending.find('\n')) != std::string::npos) {
      std::string line = pipe->pending.substr(0, newline);
      pipe->pending.erase(0, newline + 1);
      if (!line.empty() && line.back() == '\r') line.pop_back();

      // Status markers go to the UI *and* to logcat: the log is what a bug
      // report has, and it should show the same sequence the user saw.
      if (line.rfind(kStatusPrefix, 0) == 0) {
        publishStatus(line.substr(strlen(kStatusPrefix)));
      }
      __android_log_write(ANDROID_LOG_INFO, LOG_TAG, line.c_str());
    }
  }
  if (!pipe->pending.empty()) {
    __android_log_write(ANDROID_LOG_INFO, LOG_TAG, pipe->pending.c_str());
  }
  return nullptr;
}

/** Point fd 1 and 2 at a pipe whose other end feeds logcat and the UI. */
void redirectStdioToLogcat() {
  int fds[2];
  if (pipe(fds) != 0) {
    LOGE("could not create the log pipe");
    return;
  }
  LogPipe* logPipe = new (std::nothrow) LogPipe();
  if (logPipe == nullptr) {
    LOGE("could not allocate the log pipe");
    close(fds[0]);
    close(fds[1]);
    return;
  }
  logPipe->readFd = fds[0];
  pthread_t thread;
  if (pthread_create(&thread, nullptr, drainLogPipe, logPipe) != 0) {
    LOGE("could not start the log reader");
    close(fds[0]);
    close(fds[1]);
    delete logPipe;
    return;
  }
  pthread_detach(thread);
  if (dup2(fds[1], STDOUT_FILENO) < 0 || dup2(fds[1], STDERR_FILENO) < 0) {
    LOGE("could not redirect stdio to the log pipe");
  }
  close(fds[1]);
  // Line-buffered, so a log line reaches logcat when it is written rather than
  // when 4 KB accumulates.
  setvbuf(stdout, nullptr, _IOLBF, 0);
  setvbuf(stderr, nullptr, _IONBF, 0);
}

struct NodeArgs {
  int argc;
  char** argv;
};

void* startNodeThread(void* arg) {
  NodeArgs* args = static_cast<NodeArgs*>(arg);
  LOGI("starting Node.js runtime (%d args)", args->argc);
  // Never returns: `node::Start` runs the event loop until the process exits.
  int code = node::Start(args->argc, args->argv);
  LOGI("Node.js runtime exited with code %d", code);
  return nullptr;
}

}  // namespace

/**
 * Cache the JVM and the activity class while a Java thread is on the stack.
 *
 * `FindClass` resolves through the caller's class loader. Called later from the
 * Node thread it would look in the system loader and fail, so the class is
 * resolved here once and kept as a global reference.
 */
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
  gCachedVm = vm;
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env != nullptr) {
    jclass local = env->FindClass("com/cognara/app/MainActivity");
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (local != nullptr) {
      gActivityClass = static_cast<jclass>(env->NewGlobalRef(local));
      env->DeleteLocalRef(local);
    }
  }
  return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_cognara_app_NodeRuntime_setStatusListener(
    JNIEnv* env, jclass /* clazz */, jobject listener) {
  if (env == nullptr) return;
  std::lock_guard<std::mutex> lock(gStatusMutex);
  if (gStatus.callback != nullptr) {
    env->DeleteGlobalRef(gStatus.callback);
    gStatus.callback = nullptr;
    gStatus.method = nullptr;
  }
  gStatus.vm = gCachedVm;
  if (listener == nullptr || gActivityClass == nullptr || gStatus.vm == nullptr) return;
  gStatus.callback = env->NewGlobalRef(listener);
  if (gStatus.callback == nullptr) {
    if (env->ExceptionCheck()) env->ExceptionClear();
    return;
  }
  gStatus.method = env->GetMethodID(gActivityClass, "onNodeStatus", "(Ljava/lang/String;)V");
  if (gStatus.method == nullptr) {
    if (env->ExceptionCheck()) env->ExceptionClear();
    LOGE("MainActivity.onNodeStatus(String) not found");
    env->DeleteGlobalRef(gStatus.callback);
    gStatus.callback = nullptr;
  }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_cognara_app_NodeRuntime_nativeStartNode(
    JNIEnv* env, jclass /* clazz */, jobjectArray javaArgs, jstring javaWorkingDir) {
  if (env == nullptr || javaArgs == nullptr) return -1;
  // Once per process, even if a caller bypasses the Java-side guard.
  if (gNodeStarted.exchange(true)) {
    LOGI("Node.js runtime already started; refusing a second start");
    return 0;
  }
  redirectStdioToLogcat();
  const jsize count = env->GetArrayLength(javaArgs);
  if (count < 0) { gNodeStarted.store(false); return -1; }
  NodeArgs* args = new (std::nothrow) NodeArgs();
  if (args == nullptr) { gNodeStarted.store(false); return -1; }
  args->argc = count + 1;
  args->argv = static_cast<char**>(calloc(static_cast<size_t>(args->argc) + 1, sizeof(char*)));
  if (args->argv == nullptr) { delete args; gNodeStarted.store(false); return -1; }
  args->argv[0] = strdup("node");
  if (args->argv[0] == nullptr) { gNodeStarted.store(false); return -1; }
  for (jsize index = 0; index < count; index++) {
    auto element = static_cast<jstring>(env->GetObjectArrayElement(javaArgs, index));
    if (element == nullptr) {
      if (env->ExceptionCheck()) env->ExceptionClear();
      args->argv[index + 1] = strdup("");
      if (args->argv[index + 1] == nullptr) { gNodeStarted.store(false); return -1; }
      continue;
    }
    const char* utf = env->GetStringUTFChars(element, nullptr);
    if (utf == nullptr) {
      if (env->ExceptionCheck()) env->ExceptionClear();
      env->DeleteLocalRef(element);
      gNodeStarted.store(false); return -1;
    }
    args->argv[index + 1] = strdup(utf);
    env->ReleaseStringUTFChars(element, utf);
    env->DeleteLocalRef(element);
    if (args->argv[index + 1] == nullptr) { gNodeStarted.store(false); return -1; }
  }
  if (javaWorkingDir != nullptr) {
    const char* dir = env->GetStringUTFChars(javaWorkingDir, nullptr);
    if (dir == nullptr) {
      if (env->ExceptionCheck()) env->ExceptionClear();
      gNodeStarted.store(false); return -1;
    }
    // Wrong directory = relative module paths resolve elsewhere; abort
    // instead of booting a server that cannot find its own files.
    int chdirResult = chdir(dir);
    if (chdirResult != 0) LOGE("could not chdir to %s", dir);
    env->ReleaseStringUTFChars(javaWorkingDir, dir);
    if (chdirResult != 0) { gNodeStarted.store(false); return -1; }
  }
  pthread_t thread;
  if (pthread_create(&thread, nullptr, startNodeThread, args) != 0) {
    LOGE("could not start the Node.js thread");
    gNodeStarted.store(false); return -1;
  }
  pthread_detach(thread);
  return 0;
}
