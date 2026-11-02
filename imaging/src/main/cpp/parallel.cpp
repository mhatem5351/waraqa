#include "parallel.h"

#include <pthread.h>
#include <unistd.h>

#include <atomic>

namespace wq::detail {
namespace {

constexpr int kMaxThreads = 4;

struct Job {
    std::atomic<int> next{0};
    int count;
    int grain;
    void (*fn)(void*, int, int);
    void* ctx;
};

void drain(Job& job) {
    for (;;) {
        const int begin = job.next.fetch_add(job.grain, std::memory_order_relaxed);
        if (begin >= job.count) return;
        const int end = begin > job.count - job.grain ? job.count : begin + job.grain;
        job.fn(job.ctx, begin, end);
    }
}

void* threadMain(void* arg) {
    drain(*static_cast<Job*>(arg));
    return nullptr;
}

}  // namespace

void runParallel(int count, int grain, void (*fn)(void*, int, int), void* ctx) {
    if (count <= 0) return;
    if (grain < 1) grain = 1;
    Job job;
    job.count = count;
    job.grain = grain;
    job.fn = fn;
    job.ctx = ctx;

    long cores = sysconf(_SC_NPROCESSORS_ONLN);
    if (cores < 1) cores = 1;
    int extra = (cores < kMaxThreads ? static_cast<int>(cores) : kMaxThreads) - 1;
    const int chunks = (count - 1) / grain + 1;
    if (extra > chunks - 1) extra = chunks - 1;

    pthread_t threads[kMaxThreads];
    int started = 0;
    for (int i = 0; i < extra; i++) {
        if (pthread_create(&threads[started], nullptr, threadMain, &job) != 0) break;
        started++;
    }
    drain(job);
    for (int i = 0; i < started; i++) pthread_join(threads[i], nullptr);
}

}  // namespace wq::detail
