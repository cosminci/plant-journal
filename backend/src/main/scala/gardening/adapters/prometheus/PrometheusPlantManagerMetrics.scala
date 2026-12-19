package gardening.adapters.prometheus

import gardening.domain.SubstrateComponentId
import gardening.domain.plants.PlantStatus
import gardening.usecases.plants.PlantListReader.{CountArchivedPlantsResult, ListPlantsResult}
import gardening.usecases.plants.{PlantListReader, PlantManagerMetricsApi}
import io.prometheus.metrics.core.metrics.{Counter, GaugeWithCallback}
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.discard

object PrometheusPlantManagerMetrics:

  // Plant series read the journal at scrape time, so creates and archives show without a client listing plants first.
  def make(registry: PrometheusRegistry, roster: PlantListReader): PlantManagerMetricsApi =
    GaugeWithCallback
      .builder()
      .name("gardening_journal_plants")
      .help("Current plant count, by status")
      .labelNames("status")
      .callback: cb =>
        roster.list(PlantStatus.Active) match
          case ListPlantsResult.Listed(plants) => cb.call(plants.size.toDouble, "active")
          case _: ListPlantsResult.ReadFailed  => ()
        roster.countArchived match
          case CountArchivedPlantsResult.Counted(count) => cb.call(count.toDouble, "archived")
          case _: CountArchivedPlantsResult.ReadFailed  => ()
      .register(registry)
      .discard
    GaugeWithCallback
      .builder()
      .name("gardening_journal_plant_info")
      .help("Always 1; joins a plant's current display name onto its id-labeled series")
      .labelNames("plant", "name")
      .callback: cb =>
        PlantStatus.values.foreach: status =>
          roster.list(status) match
            case ListPlantsResult.Listed(plants) =>
              plants.foreach(plant => cb.call(1.0, plant.id.value, plant.details.maybeNickname.fold(plant.details.species.value)(_.value)))
            case _: ListPlantsResult.ReadFailed => ()
      .register(registry)
      .discard
    val substrateComponentUsageTotal = Counter
      .builder()
      .name("gardening_journal_substrate_component_usage_total")
      .help("Substrate component usage, by component")
      .labelNames("component")
      .register(registry)
    LivePlantsMetrics(substrateComponentUsageTotal)

  final private class LivePlantsMetrics(substrateComponentUsageTotal: Counter) extends PlantManagerMetricsApi:

    override def incrementSubstrateComponent(component: SubstrateComponentId): Unit =
      substrateComponentUsageTotal.labelValues(component.value.toString).inc()
