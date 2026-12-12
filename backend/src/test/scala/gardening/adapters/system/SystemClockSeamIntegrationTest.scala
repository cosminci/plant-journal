package gardening.adapters.system

import gardening.capabilities.Clock

import java.time.Instant

class SystemClockSeamIntegrationTest extends munit.FunSuite:

  test("should sample the system wall clock"):
    val clock: Clock = SystemClock
    val before       = Instant.now()

    val sampled = clock.now()
    val after   = Instant.now()

    assert(!sampled.isBefore(before) && !sampled.isAfter(after))
