package gardening.adapters.prometheus

import gardening.TestIds.buildUuid
import gardening.domain.{PesticideId, PlantId, SubstrateComponentId}
import gardening.domain.operations.{ActionType, MoistureLevel}
import gardening.domain.plants.PlantStatus
import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.{CounterSnapshot, GaugeSnapshot, Labels}
import munit.FunSuite

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import java.util.concurrent.atomic.AtomicInteger

class PrometheusLabelSeamIntegrationTest extends FunSuite:
  List(
    ActionType.Watered    -> "watered",
    ActionType.Showered   -> "showered",
    ActionType.Fertilized -> "fertilized",
    ActionType.Pesticide  -> "pesticide",
    ActionType.Pruned     -> "pruned",
    ActionType.NoAction   -> "noAction"
  ).foreach: (action, label) =>
    test(s"should publish action $action as $label"):
      val registry = new PrometheusRegistry
      PrometheusOperationLedgerMetrics.make(registry, _ => ()).incrementAction(action)

      assertEquals(scrapeMetricSamples(registry, "gardening_journal_operations"), Vector(Labels.of("action", label) -> 1.0))

  List(
    MoistureLevel.Wet           -> "wet",
    MoistureLevel.ModeratePlus  -> "moderatePlus",
    MoistureLevel.ModerateMinus -> "moderateMinus",
    MoistureLevel.Dry           -> "dry",
    MoistureLevel.NoReading     -> "noReading"
  ).foreach: (moisture, label) =>
    test(s"should publish moisture $moisture as $label"):
      val registry = new PrometheusRegistry
      PrometheusOperationLedgerMetrics.make(registry, _ => ()).incrementMoisture(moisture)

      assertEquals(scrapeMetricSamples(registry, "gardening_journal_moisture_readings"), Vector(Labels.of("level", label) -> 1.0))

  List(PlantStatus.Active -> "active", PlantStatus.Archived -> "archived").foreach: (status, label) =>
    test(s"should publish plant status $status as $label"):
      val registry = new PrometheusRegistry
      PrometheusPlantManagerMetrics.make(registry).setPlantsCount(status, count = 3)

      assertEquals(scrapeMetricSamples(registry, "gardening_journal_plants"), Vector(Labels.of("status", label) -> 3.0))

  test("should scrape the current attention connection count"):
    val registry    = new PrometheusRegistry
    val connections = new AtomicInteger(1)
    PrometheusAttentionFeedMetrics.register(registry, () => connections.get())
    connections.set(2)

    assertEquals(scrapeMetricSamples(registry, "gardening_attention_feed_connections"), Vector(Labels.EMPTY -> 2.0))

  test("should publish each plant's watering urgency ratio"):
    val registry = new PrometheusRegistry
    val plant    = PlantId(buildUuid(1).toString)
    PrometheusPlantAttentionMonitorMetrics.make(registry).setWateringUrgencyRatio(plant, ratio = 1.25)

    assertEquals(scrapeMetricSamples(registry, "gardening_attention_urgency_ratio"), Vector(Labels.of("plant", plant.value) -> 1.25))

  test("should publish each plant's watering cadence in fractional seconds"):
    val registry = new PrometheusRegistry
    val plant    = PlantId(buildUuid(1).toString)
    PrometheusPlantAttentionMonitorMetrics.make(registry).setWateringCadence(plant, 1500.millis)

    assertEquals(scrapeMetricSamples(registry, "gardening_attention_watering_cadence_seconds"), Vector(Labels.of("plant", plant.value) -> 1.5))

  test("should publish the current display name for each substrate component"):
    val registry  = new PrometheusRegistry
    val component = SubstrateComponentId(buildUuid(1))
    val metrics   = PrometheusSubstrateCatalogMetrics.make(registry)
    metrics.setComponentDisplayNames(Vector(component -> "Old name"))
    metrics.setComponentDisplayNames(Vector(component -> "Perlite"))

    val expected = Vector(Labels.of("component", component.value.toString, "name", "Perlite") -> 1.0)
    assertEquals(scrapeMetricSamples(registry, "gardening_journal_substrate_component_info"), expected)

  test("should publish the current display name for each pesticide"):
    val registry  = new PrometheusRegistry
    val pesticide = PesticideId(buildUuid(1))
    val metrics   = PrometheusPesticideCatalogMetrics.make(registry)
    metrics.setPesticideDisplayNames(Vector(pesticide -> "Old name"))
    metrics.setPesticideDisplayNames(Vector(pesticide -> "Neem oil"))

    val expected = Vector(Labels.of("pesticide", pesticide.value.toString, "name", "Neem oil") -> 1.0)
    assertEquals(scrapeMetricSamples(registry, "gardening_journal_pesticide_info"), expected)

  private def scrapeMetricSamples(registry: PrometheusRegistry, name: String): Vector[(Labels, Double)] =
    registry.scrape().iterator().asScala.filter(_.getMetadata.getName.equals(name)).flatMap:
      case snapshot: CounterSnapshot => snapshot.getDataPoints.asScala.map(point => point.getLabels -> point.getValue)
      case snapshot: GaugeSnapshot   => snapshot.getDataPoints.asScala.map(point => point.getLabels -> point.getValue)
      case snapshot                  => fail(s"unexpected metric snapshot: $snapshot")
    .toVector
