#pragma once

namespace pebblelog {

enum WriteResult : int {
    kAccepted = 0, kFiltered = 1, kLogcatOnly = 2, kNotReady = -1,
    kQueueFull = -2, kInvalidArgument = -3, kClosed = -4, kUnavailable = -5
};

}  // namespace pebblelog
