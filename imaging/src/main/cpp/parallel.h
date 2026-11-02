#pragma once

namespace wq {

namespace detail {
void runParallel(int count, int grain, void (*fn)(void*, int, int), void* ctx);
}

// Calls f(begin, end) over [0, count) from a few short-lived threads. Chunks are claimed dynamically,
// so big and little cores share the load evenly. The caller's thread always works too, which means the
// range still completes if no thread could be created. f must not allocate without handling failure.
template <typename F>
void parallelFor(int count, int grain, F&& f) {
    auto thunk = [](void* ctx, int begin, int end) { (*static_cast<decltype(&f)>(ctx))(begin, end); };
    detail::runParallel(count, grain, thunk, &f);
}

}  // namespace wq
