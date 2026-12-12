#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <iterator>
#include <memory>
#include <string>
#include <utility>

#include "engine.h"

namespace {

// Never destroyed: exit() must not join the engine thread. TunEngine is
// thread-safe, so no lock is needed here.
tunspot::TunEngine &engine() {
  static auto &instance = *new tunspot::TunEngine;
  return instance;
}

// JNIEnv of the current thread, which is attached for the lifetime of this
// object if it was not.
class ScopedEnv {
public:
  explicit ScopedEnv(JavaVM *vm) : vm_(vm) {
    if (vm->GetEnv(reinterpret_cast<void **>(&env_), JNI_VERSION_1_6) !=
        JNI_EDETACHED)
      return;
    JavaVMAttachArgs args{JNI_VERSION_1_6, "tunspot", nullptr};
    attached_ = vm->AttachCurrentThread(&env_, &args) == JNI_OK;
    if (!attached_)
      env_ = nullptr;
  }
  ScopedEnv(const ScopedEnv &) = delete;
  ScopedEnv &operator=(const ScopedEnv &) = delete;
  ~ScopedEnv() {
    if (attached_)
      vm_->DetachCurrentThread();
  }

  JNIEnv *get() const { return env_; }

private:
  JavaVM *const vm_;
  JNIEnv *env_ = nullptr;
  bool attached_ = false;
};

// Owned by the on_error function of a run, so the reference lives exactly as
// long as onError() may be called.
class Callback {
public:
  Callback(JNIEnv *env, jobject obj, jmethodID on_error)
      : obj_(env->NewGlobalRef(obj)), on_error_(on_error) {
    env->GetJavaVM(&vm_);
  }
  Callback(const Callback &) = delete;
  Callback &operator=(const Callback &) = delete;
  ~Callback() {
    const ScopedEnv env(vm_);
    if (env.get())
      env.get()->DeleteGlobalRef(obj_);
  }

  void on_error(int err, const std::string &msg) const {
    __android_log_print(ANDROID_LOG_ERROR, "tunspot", "%s (%d)", msg.c_str(),
                        err);
    const ScopedEnv scoped(vm_);
    JNIEnv *env = scoped.get();
    if (!env)
      return;
    if (jstring str = env->NewStringUTF(msg.c_str())) {
      env->CallVoidMethod(obj_, on_error_, static_cast<jint>(err), str);
      // An exception thrown by the callback must survive neither the detach nor
      // the return to nativeStart().
      if (!env->ExceptionCheck())
        return env->DeleteLocalRef(str);
    }
    env->ExceptionDescribe();
    env->ExceptionClear();
  }

private:
  JavaVM *vm_ = nullptr;
  const jobject obj_;
  const jmethodID on_error_;
};

std::string to_string(JNIEnv *env, jstring str) {
  if (!str)
    return {};
  const char *chars = env->GetStringUTFChars(str, nullptr);
  if (!chars)
    return {};
  std::string res(chars);
  env->ReleaseStringUTFChars(str, chars);
  return res;
}

} // namespace

extern "C" {

// Takes ownership of tunFd, even on failure.
JNIEXPORT jboolean JNICALL Java_me_aap_tunspot_core_TunEngine_nativeStart(
    JNIEnv *env, jobject, jint tunFd, jint mtu, jstring searchDomain,
    jobject callbackObj) {
  std::string domain = to_string(env, searchDomain);
  const jmethodID on_error =
      callbackObj && !env->ExceptionCheck()
          ? env->GetMethodID(env->GetObjectClass(callbackObj), "onError",
                             "(ILjava/lang/String;)V")
          : nullptr;
  if (env->ExceptionCheck()) {
    if (tunFd >= 0)
      ::close(tunFd);
    return JNI_FALSE;
  }

  std::function<void(int, std::string)> fn;
  if (on_error)
    fn = [cb = std::make_shared<Callback>(env, callbackObj, on_error)](
             int err, const std::string &msg) { cb->on_error(err, msg); };
  // The engine rejects an MTU of 0.
  const auto mtu16 = static_cast<uint16_t>(mtu > 0 && mtu <= 0xFFFF ? mtu : 0);
  return engine().start(tunFd, mtu16, std::move(domain), std::move(fn))
             ? JNI_TRUE
             : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_me_aap_tunspot_core_TunEngine_nativeStop(JNIEnv *,
                                                                     jobject) {
  engine().stop();
}

JNIEXPORT void JNICALL Java_me_aap_tunspot_core_TunEngine_nativeUpdateConfig(
    JNIEnv *env, jobject, jstring searchDomain) {
  std::string domain = to_string(env, searchDomain);
  if (!env->ExceptionCheck())
    engine().update_search_domain(std::move(domain));
}

// [rx_bytes, tx_bytes, tcp_sessions, udp_sessions, icmp_sessions]
JNIEXPORT jlongArray JNICALL
Java_me_aap_tunspot_core_TunEngine_nativeGetStats(JNIEnv *env, jobject) {
  const tunspot::EngineStats s = engine().stats();
  const jlong values[] = {
      static_cast<jlong>(s.rx_bytes), static_cast<jlong>(s.tx_bytes),
      static_cast<jlong>(s.tcp_sessions), static_cast<jlong>(s.udp_sessions),
      static_cast<jlong>(s.icmp_sessions)};
  const auto len = static_cast<jsize>(std::size(values));
  jlongArray res = env->NewLongArray(len);
  if (res)
    env->SetLongArrayRegion(res, 0, len, values);
  return res;
}

} // extern "C"
