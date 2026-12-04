#include <cstring>

#include "TestFramework.h"
#include "engine/Engine.h"

// Usage: bybobylab_tests [substring-filter]
//        bybobylab_tests --describe      prints the engine description JSON (effects, amps, cabinets, meters)
int main(int argc, char** argv) {
    using namespace bybobylab::test;
    if (argc > 1 && std::strcmp(argv[1], "--describe") == 0) {
        bybobylab::Engine engine;
        std::fputs(engine.describeJson().c_str(), stdout);
        return 0;
    }
    std::setvbuf(stdout, nullptr, _IONBF, 0);  // keep the log complete even if a test crashes
    const char* filter = argc > 1 ? argv[1] : nullptr;
    int run = 0;
    for (const TestCase& t : registry()) {
        if (filter && t.name.find(filter) == std::string::npos) continue;
        const int before = failures();
        std::printf("[ RUN  ] %s\n", t.name.c_str());
        std::fflush(stdout);
        try {
            t.fn();
        } catch (const std::exception& e) {
            report(false, "exception", __FILE__, __LINE__, e.what());
        } catch (...) {
            report(false, "unknown exception", __FILE__, __LINE__);
        }
        std::printf("[ %s ] %s\n", failures() == before ? " OK " : "FAIL", t.name.c_str());
        ++run;
    }
    std::printf("\n%d tests, %d checks, %d failures\n", run, checks(), failures());
    return failures() == 0 ? 0 : 1;
}
