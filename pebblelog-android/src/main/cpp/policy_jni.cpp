#include "ingress.h"
#include "engine.h"
#include "policy.h"
#include <string.h>

namespace pebblelog {
jboolean configure(JNIEnv* env, jclass, jintArray settings, jobjectArray names, jintArray levels) {
    if (!settings || !names || !levels || env->GetArrayLength(settings) != 5) return false;
    const jsize count = env->GetArrayLength(names);
    if (count < 0 || static_cast<size_t>(count) > kMaxRules || env->GetArrayLength(levels) != count) return false;
    jint values[5]{}, minimums[kMaxRules]{};
    env->GetIntArrayRegion(settings, 0, 5, values);
    if (count) env->GetIntArrayRegion(levels, 0, count, minimums);
    if (env->ExceptionCheck() || (values[1] & ~3) || values[2] < 1 || values[3] < 1 || values[4] < 1) return false;
    IngressPolicy policy{};
    policy.minimum = values[0];
    policy.mirror = (values[1] & 1) != 0;
    policy.storage = (values[1] & 2) != 0;
    policy.records = static_cast<uint32_t>(values[2]);
    policy.bytes = static_cast<uint32_t>(values[3]);
    policy.interval = static_cast<uint32_t>(values[4]);
    policy.count = static_cast<size_t>(count);
    for (jsize i = 0; i < count; ++i) {
        const int level = minimums[i];
        if (!((level >= 2 && level <= 8) || (level >= -8 && level <= -2))) return false;
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (!name) return false;
        Utf8Text text;
        const bool valid = encodeUtf8(env, name, kMaxRuleBytes, text);
        env->DeleteLocalRef(name);
        if (!valid || text.truncated || text.replaced || !text.size) return false;
        auto& rule = policy.rules[i];
        rule.prefix = level < 0;
        rule.minimum = static_cast<uint8_t>(level < 0 ? -level : level);
        rule.size = static_cast<uint16_t>(text.size);
        memcpy(rule.text, text.data, text.size);
    }
    if (!installPolicy(policy)) return false;
    prepareEngine();
    return true;
}
}  // namespace pebblelog
