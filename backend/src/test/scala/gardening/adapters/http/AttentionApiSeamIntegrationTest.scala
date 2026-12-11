package gardening.adapters.http

import gardening.usecases.PlantAttentionMonitor.RefreshAttentionResult
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.attention.*
import gardening.usecases.PlantAttentionMonitor
import io.circe.parser.parse
import io.github.iltotore.iron.autoRefine
import ox.flow.Flow
import ox.supervised
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{Response, basicRequest}
import sttp.model.{StatusCode, Uri}
import sttp.tapir.server.stub.TapirStubInterpreter

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

class AttentionApiSeamIntegrationTest extends munit.FunSuite:

  test("should expose the attention projection with its existing wire shape"):
    val date           = Instant.parse("2026-01-01T00:00:00Z")
    val plantAttention = Vector(
      PlantAttention(PlantId("unknown"), WateringAttention.Unavailable(sampleCount = 4, maybeElapsed = 12.hours.some)),
      PlantAttention(PlantId("p1"), WateringAttention.RedAlert(sampleCount = 5, averageInterval = 24.hours, elapsed = 49.hours)),
      PlantAttention(PlantId("current"), WateringAttention.Current(sampleCount = 5, averageInterval = 24.hours, elapsed = 12.hours)),
      PlantAttention(PlantId("zero-average"), WateringAttention.Overdue(sampleCount = 5, averageInterval = 0.millis, elapsed = 1.milli))
    )
    val projection = AttentionProjection(measuredAt = date, plants = plantAttention)
    val server     = buildAttentionApi(projections = Vector(projection))

    val response = basicRequest.get(Uri.unsafeParse("http://test/attention")).send(server)

    val expected =
      s"""{
         |  "measuredAt": "$date",
         |  "plants": [
         |    {
         |      "plantId": "unknown",
         |      "watering": {"sampleCount":4,"elapsedMillis":"43200000","kind":"unavailable"}
         |    },
         |    {
         |      "plantId": "p1",
         |      "watering": {"sampleCount":5,"averageIntervalMillis":"86400000","elapsedMillis":"176400000","kind":"redAlert"}
         |    },
         |    {
         |      "plantId": "current",
         |      "watering": {"sampleCount":5,"averageIntervalMillis":"86400000","elapsedMillis":"43200000","kind":"current"}
         |    },
         |    {
         |      "plantId": "zero-average",
         |      "watering": {"sampleCount":5,"averageIntervalMillis":"0","elapsedMillis":"1","kind":"overdue"}
         |    }
         |  ]
         |}""".stripMargin
    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Ok -> parseJson(expected))

  test("should push the current projection immediately on connect, then again only once it changes"):
    val date         = Instant.parse("2026-01-01T00:00:00Z")
    val initial      = AttentionProjection(measuredAt = date, plants = Vector.empty)
    val changed      = AttentionProjection(measuredAt = date.plusSeconds(1), plants = Vector.empty)
    val heartbeats   = buildHeartbeats(now = date)
    val attention    = buildAttention(projections = Vector(initial, initial, changed), onRead = () => assertEquals(heartbeats.liveCount, 1))
    val pollInterval = 1.milli

    val pushed = supervised:
      val stillConnected = Flow.tick(1.hour, "still connected")
      AttentionApi.buildAttentionFeed(attention, pollInterval, heartbeats)(stillConnected).take(2).runToList()

    val expectedPushed = List(initial, changed)
    assertEquals(pushed, expectedPushed)
    assertEquals(heartbeats.liveCount, 0)

  test("should push the current projection immediately to every newly connected browser"):
    val date           = Instant.parse("2026-01-01T00:00:00Z")
    val plantAttention = Vector(
      PlantAttention(PlantId("unknown"), WateringAttention.Unavailable(sampleCount = 4, maybeElapsed = 12.hours.some)),
      PlantAttention(PlantId("p1"), WateringAttention.RedAlert(sampleCount = 5, averageInterval = 24.hours, elapsed = 49.hours)),
      PlantAttention(PlantId("current"), WateringAttention.Current(sampleCount = 5, averageInterval = 24.hours, elapsed = 12.hours)),
      PlantAttention(PlantId("zero-average"), WateringAttention.Overdue(sampleCount = 5, averageInterval = 0.millis, elapsed = 1.milli))
    )
    val projection   = AttentionProjection(measuredAt = date, plants = plantAttention)
    val pollInterval = 1.milli
    val heartbeats   = buildHeartbeats(now = date)

    val pushedByConnection = supervised:
      val tick = Flow.tick(1.hour, "connected")
      List.fill(2):
        val attention = buildAttention(projections = Vector(projection))
        AttentionApi.buildAttentionFeed(attention, pollInterval, heartbeats)(tick).take(1).runToList()

    assertEquals(pushedByConnection, List.fill(2)(List(projection)))

  test("should expose the HTTP and websocket feed endpoints for the composition root to wire up"):
    val date       = Instant.parse("2026-01-01T00:00:00Z")
    val projection = AttentionProjection(measuredAt = date, plants = Vector.empty)
    val attention  = buildAttention(projections = Vector(projection))
    val heartbeats = buildHeartbeats(now = date)

    val endpoints = AttentionApi.serverEndpoints(using attention, heartbeats)

    val describedEndpoints = endpoints.map: server =>
      s"${server.endpoint.method.getOrElse(fail("endpoint without a method"))} ${server.endpoint.showPathTemplate()}"
    val expectedEndpoints = List("GET /attention", "GET /attention/feed")
    assertEquals(describedEndpoints, expectedEndpoints)

  private def buildAttention(projections: Vector[AttentionProjection], onRead: () => Unit = () => ()) =
    val projectionIndex = AtomicInteger(0)
    new PlantAttentionMonitor:
      override def current: AttentionProjection =
        onRead()
        projections.lift(projectionIndex.getAndIncrement()).orElse(projections.lastOption).getOrElse(fail("missing attention projection"))
      override def refreshAll(): RefreshAttentionResult = fail("attention must not be refreshed by a read path")

  private def buildAttentionApi(projections: Vector[AttentionProjection]) =
    val attention = buildAttention(projections)
    TapirStubInterpreter(SttpBackendStub.synchronous).whenServerEndpointsRunLogic(List(AttentionApi.httpServerEndpoint(using attention))).backend()

  private def buildHeartbeats(now: Instant) = ConnectionHeartbeats.make(staleness = 5.seconds)(using () => now)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parse(response.body.merge).fold(error => fail(error.message), identity)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
