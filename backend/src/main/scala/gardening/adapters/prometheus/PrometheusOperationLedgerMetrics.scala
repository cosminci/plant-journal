package gardening.adapters.prometheus

import gardening.domain.PesticideId
import gardening.domain.PlantId
import gardening.domain.SubstrateComponentId
import gardening.domain.operations.ActionType
import gardening.domain.operations.MoistureLevel
import gardening.ports.OperationLedgerMetricsApi
import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.model.registry.PrometheusRegistry

object PrometheusOperationLedgerMetrics:

  def make(registry: PrometheusRegistry, recordSubstrateComponent: SubstrateComponentId => Unit): OperationLedgerMetricsApi =
    val operationsTotal = Counter
      .builder()
      .name("gardening_journal_operations_total")
      .help("Care actions logged, by action type")
      .labelNames("action")
      .register(registry)
    val moistureReadingsTotal = Counter
      .builder()
      .name("gardening_journal_moisture_readings_total")
      .help("Moisture readings recorded, by level")
      .labelNames("level")
      .register(registry)
    val repotsTotal = Counter
      .builder()
      .name("gardening_journal_repots_total")
      .help("Repots logged, by plant")
      .labelNames("plant")
      .register(registry)
    val pesticideApplicationsTotal = Counter
      .builder()
      .name("gardening_journal_pesticide_applications_total")
      .help("Pesticide applications logged, by pesticide")
      .labelNames("pesticide")
      .register(registry)
    LiveOperationsMetrics(operationsTotal, moistureReadingsTotal, repotsTotal, recordSubstrateComponent, pesticideApplicationsTotal)

  final private class LiveOperationsMetrics(
      operationsTotal: Counter,
      moistureReadingsTotal: Counter,
      repotsTotal: Counter,
      recordSubstrateComponent: SubstrateComponentId => Unit,
      pesticideApplicationsTotal: Counter
  ) extends OperationLedgerMetricsApi:

    override def incrementAction(kind: ActionType): Unit       = operationsTotal.labelValues(encodeActionLabel(kind)).inc()
    override def incrementMoisture(level: MoistureLevel): Unit = moistureReadingsTotal.labelValues(encodeMoistureLabel(level)).inc()
    override def incrementRepot(plant: PlantId): Unit          = repotsTotal.labelValues(plant.value).inc()

    override def incrementSubstrateComponent(component: SubstrateComponentId): Unit =
      recordSubstrateComponent(component)

    override def incrementPesticide(pesticide: PesticideId): Unit =
      pesticideApplicationsTotal.labelValues(pesticide.value.toString).inc()

    private def encodeActionLabel(kind: ActionType) = kind match
      case ActionType.Watered    => "watered"
      case ActionType.Showered   => "showered"
      case ActionType.Fertilized => "fertilized"
      case ActionType.Pesticide  => "pesticide"
      case ActionType.Pruned     => "pruned"
      case ActionType.NoAction   => "noAction"

    private def encodeMoistureLabel(level: MoistureLevel) = level match
      case MoistureLevel.Wet           => "wet"
      case MoistureLevel.ModeratePlus  => "moderatePlus"
      case MoistureLevel.ModerateMinus => "moderateMinus"
      case MoistureLevel.Dry           => "dry"
      case MoistureLevel.NoReading     => "noReading"
