package gardening.adapters.prometheus

import gardening.domain.PlantId
import gardening.domain.SubstrateComponentId
import gardening.domain.plants.PlantStatus
import gardening.ports.PlantManagerMetricsApi
import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Gauge
import io.prometheus.metrics.core.metrics.GaugeWithCallback
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.discard

import java.util.concurrent.atomic.AtomicReference

object PrometheusPlantManagerMetrics:

  def make(registry: PrometheusRegistry): PlantManagerMetricsApi =
    val plantsCount = Gauge
      .builder()
      .name("gardening_journal_plants")
      .help("Current plant count, by status")
      .labelNames("status")
      .register(registry)
    val substrateComponentUsageTotal = Counter
      .builder()
      .name("gardening_journal_substrate_component_usage_total")
      .help("Substrate component usage, by component")
      .labelNames("component")
      .register(registry)
    val displayNames = AtomicReference(Map.empty[PlantStatus, Vector[(PlantId, String)]])
    GaugeWithCallback
      .builder()
      .name("gardening_journal_plant_info")
      .help("Always 1; joins a plant's current display name onto its id-labeled series")
      .labelNames("plant", "name")
      .callback(cb => displayNames.get().values.flatten.foreach((id, name) => cb.call(1.0, id.value, name)))
      .register(registry)
    LivePlantsMetrics(plantsCount, substrateComponentUsageTotal, displayNames)

  final private class LivePlantsMetrics(
      plantsCount: Gauge,
      substrateComponentUsageTotal: Counter,
      displayNames: AtomicReference[Map[PlantStatus, Vector[(PlantId, String)]]]
  ) extends PlantManagerMetricsApi:

    override def setPlantsCount(status: PlantStatus, count: Long): Unit =
      plantsCount.labelValues(encodePlantStatusLabel(status)).set(count.toDouble)

    override def incrementSubstrateComponent(component: SubstrateComponentId): Unit =
      substrateComponentUsageTotal.labelValues(component.value.toString).inc()

    override def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit =
      displayNames.updateAndGet(_.updated(status, plants)).discard

    private def encodePlantStatusLabel(status: PlantStatus) = status match
      case PlantStatus.Active   => "active"
      case PlantStatus.Archived => "archived"
