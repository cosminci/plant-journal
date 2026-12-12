package gardening.capabilities

import gardening.domain.{PesticideId, PlantId, SubstrateComponentId}
import gardening.domain.operations.{ActionType, MoistureLevel}
import gardening.domain.plants.PlantStatus
import gardening.ports.{OperationLedgerMetricsApi, PesticideCatalogMetricsApi, PlantAttentionMonitorMetricsApi, PlantManagerMetricsApi, SubstrateCatalogMetricsApi}
import org.slf4j.LoggerFactory

import scala.concurrent.duration.FiniteDuration

trait TestImplicits:

  export gardening.TestIds.buildUuid

  given log: Logger =
    val underlying = LoggerFactory.getLogger("gardening-test")
    Logger.make(underlying.info, underlying.error)

  given PlantManagerMetricsApi with
    def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
    def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
    def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit = ()

  given PesticideCatalogMetricsApi with
    def setPesticideDisplayNames(pesticides: Vector[(PesticideId, String)]): Unit = ()

  given SubstrateCatalogMetricsApi with
    def setComponentDisplayNames(components: Vector[(SubstrateComponentId, String)]): Unit = ()

  given OperationLedgerMetricsApi with
    def incrementAction(kind: ActionType): Unit                            = ()
    def incrementRepot(plant: PlantId): Unit                               = ()
    def incrementMoisture(level: MoistureLevel): Unit                      = ()
    def incrementSubstrateComponent(component: SubstrateComponentId): Unit = ()
    def incrementPesticide(pesticide: PesticideId): Unit                   = ()

  given PlantAttentionMonitorMetricsApi with
    def setWateringUrgencyRatio(plant: PlantId, ratio: Double): Unit      = ()
    def setWateringCadence(plant: PlantId, cadence: FiniteDuration): Unit = ()
