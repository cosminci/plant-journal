package gardening.adapters.prometheus

import gardening.domain.{PesticideId, PlantId, SubstrateComponentId}
import gardening.domain.operations.{ActionType, MoistureLevel}
import gardening.domain.plants.PlantStatus
import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.{CounterSnapshot, GaugeSnapshot}
import munit.FunSuite

import java.util.UUID
import scala.jdk.CollectionConverters.*

class PrometheusJournalMetricsSeamIntegrationTest extends FunSuite:
  test("should report plant and operation metrics with one shared substrate usage counter"):
    val registry   = new PrometheusRegistry
    val plants     = PrometheusPlantManagerMetrics.make(registry)
    val operations = PrometheusOperationLedgerMetrics.make(registry, plants.incrementSubstrateComponent)
    val plant      = PlantId("fern")
    val component  = SubstrateComponentId(UUID.randomUUID())
    val pesticide  = PesticideId(UUID.randomUUID())

    plants.setPlantsCount(PlantStatus.Active, 1)
    plants.setPlantsCount(PlantStatus.Archived, count = 0)
    plants.setPlantsDisplayNames(PlantStatus.Active, Vector(plant -> "Fern"))
    plants.incrementSubstrateComponent(component)
    operations.incrementSubstrateComponent(component)
    operations.incrementRepot(plant)
    operations.incrementPesticide(pesticide)
    ActionType.values.foreach(operations.incrementAction)
    MoistureLevel.values.foreach(operations.incrementMoisture)

    val samples = registry.scrape().iterator().asScala.flatMap:
      case counter: CounterSnapshot =>
        counter.getDataPoints.asScala.map(point => counter.getMetadata.getName -> point.getValue)
      case gauge: GaugeSnapshot =>
        gauge.getDataPoints.asScala.map(point => gauge.getMetadata.getName -> point.getValue)
      case _ => Iterator.empty
    val valuesByMetric = samples.toVector.groupMap { case (metric, _) => metric } { case (_, value) => value }.view.mapValues(_.sorted).toMap
    val expected       = Map(
      "gardening_journal_substrate_component_usage" -> Vector(2.0),
      "gardening_journal_repots"                    -> Vector(1.0),
      "gardening_journal_pesticide_applications"    -> Vector(1.0),
      "gardening_journal_operations"                -> Vector.fill(ActionType.values.length)(1.0),
      "gardening_journal_moisture_readings"         -> Vector.fill(MoistureLevel.values.length)(1.0),
      "gardening_journal_plants"                    -> Vector(0.0, 1.0),
      "gardening_journal_plant_info"                -> Vector(1.0)
    )
    assertEquals(valuesByMetric, expected)
