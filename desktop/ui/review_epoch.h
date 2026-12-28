#pragma once
#include <cstdint>

// Qt confirmation dialogs run a nested event loop. A review remains valid
// only for the same owner/draft generation after the user answers.
struct DashboardReviewEpoch {
    using Ticket = std::uint64_t;
    constexpr Ticket capture() const { return generation; }
    constexpr void invalidate() { ++generation; }
    constexpr bool admits(Ticket ticket, bool current) const {
        return current && ticket == generation;
    }
private:
    Ticket generation = 0;
};
static_assert([] {
    DashboardReviewEpoch review;
    const auto original = review.capture();
    if (!review.admits(original, true) || review.admits(original, false)) return false;
    review.invalidate();
    if (review.admits(original, true)) return false;
    const auto replacement = review.capture();
    return review.admits(replacement, true);
}());
