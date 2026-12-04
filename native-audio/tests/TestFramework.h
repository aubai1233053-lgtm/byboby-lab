// Byboby-lab - minimal self-registering test framework for the native engine (no external dependencies).
#pragma once

#include <cmath>
#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace bybobylab::test {

struct TestCase {
    std::string name;
    std::function<void()> fn;
};

inline std::vector<TestCase>& registry() {
    static std::vector<TestCase> r;
    return r;
}
inline int& failures() {
    static int f = 0;
    return f;
}
inline int& checks() {
    static int c = 0;
    return c;
}

struct Registrar {
    Registrar(const char* name, std::function<void()> fn) { registry().push_back({name, std::move(fn)}); }
};

inline void report(bool ok, const char* expr, const char* file, int line, const std::string& detail = "") {
    ++checks();
    if (!ok) {
        ++failures();
        std::printf("    FAILED %s:%d  %s  %s\n", file, line, expr, detail.c_str());
    }
}

}  // namespace bybobylab::test

#define BYBOBYLAB_TEST(name)                                                                  \
    static void bybobylab_test_##name();                                                      \
    static ::bybobylab::test::Registrar bybobylab_reg_##name(#name, &bybobylab_test_##name);        \
    static void bybobylab_test_##name()

#define CHECK(expr) ::bybobylab::test::report(bool(expr), #expr, __FILE__, __LINE__)
#define CHECK_MSG(expr, msg) ::bybobylab::test::report(bool(expr), #expr, __FILE__, __LINE__, (msg))
#define CHECK_NEAR(a, b, tol)                                                                              \
    ::bybobylab::test::report(std::fabs(double(a) - double(b)) <= double(tol), #a " ~= " #b, __FILE__, __LINE__, \
                           "got " + std::to_string(double(a)) + ", expected " + std::to_string(double(b)))
