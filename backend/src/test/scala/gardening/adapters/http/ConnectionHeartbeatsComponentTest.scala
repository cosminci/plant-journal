package gardening.adapters.http

import gardening.TestIds.buildUuid

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

class ConnectionHeartbeatsComponentTest extends munit.FunSuite:

  test("should count every independently touched connection"):
    val now              = AtomicReference(Instant.parse("2026-01-01T00:00:00Z"))
    val heartbeats       = buildHeartbeats(now)
    val firstConnection  = buildUuid(1)
    val secondConnection = buildUuid(2)

    heartbeats.touch(firstConnection)
    heartbeats.touch(secondConnection)

    assertEquals(heartbeats.liveCount, 2)

  test("should keep counting a connection as long as it keeps touching within the staleness window"):
    val start      = Instant.parse("2026-01-01T00:00:00Z")
    val now        = AtomicReference(start)
    val heartbeats = buildHeartbeats(now)
    val connection = buildUuid(1)

    heartbeats.touch(connection)
    now.set(start.plusSeconds(4))
    heartbeats.touch(connection)
    val countAfterTouch = heartbeats.liveCount
    now.set(start.plusSeconds(8))
    val countAfterOriginalExpiry = heartbeats.liveCount

    assertEquals(countAfterTouch, 1)
    assertEquals(countAfterOriginalExpiry, 1)

  test("should stop counting a connection once it goes silent past the staleness window"):
    val start      = Instant.parse("2026-01-01T00:00:00Z")
    val now        = AtomicReference(start)
    val heartbeats = buildHeartbeats(now)
    val connection = buildUuid(1)

    heartbeats.touch(connection)
    now.set(start.plusSeconds(10))

    assertEquals(heartbeats.liveCount, 0)

  private def buildHeartbeats(now: AtomicReference[Instant]) = ConnectionHeartbeats.make(staleness = 5.seconds)(using () => now.get())
