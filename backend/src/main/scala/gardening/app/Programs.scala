package gardening.app

import gardening.adapters.file.FilePhotoContentStore
import gardening.adapters.image.ImagePhotoThumbnailGenerator
import gardening.adapters.prometheus.*
import gardening.adapters.sqlite.*
import gardening.adapters.system.{SystemClock, UuidIdGenerator}
import gardening.capabilities.{ExclusiveLock, Logger}
import gardening.domain.plants.PlantStatus
import gardening.ports.*
import gardening.usecases.*
import gardening.usecases.PlantAttentionMonitor.StartAttentionResult
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.*
import ox.scheduling.{Schedule, repeat}

// Composition of adapters, usecases, and the refresh fiber.
// $COVERAGE-OFF$
final case class Programs(
    plants: PlantManager,
    photos: PhotoManager,
    operations: OperationLedger,
    plantAttentionMonitor: PlantAttentionMonitor,
    substrateCatalog: SubstrateCatalog,
    pesticideCatalog: PesticideCatalog
)

object Programs:

  def make(resources: AppResources, config: AppConfig, registry: PrometheusRegistry)(using Ox)(using log: Logger): Programs =
    val plantStore     = SqlitePlantStore.make(resources.transactor)
    val dormancyStore  = SqliteDormancyStore.make(resources.transactor)
    val photos         = SqlitePhotoStore.make(resources.transactor)
    val journal        = SqlitePhotoWriteJournal.make(resources.transactor)
    val operationStore = SqliteOperationStore.make(resources.transactor)
    val photoFiles     = FilePhotoContentStore.make(config.storage.photosDir)
    val substrateStore = SqliteSubstrateStore.make(resources.transactor)
    val pesticideStore = SqlitePesticideStore.make(resources.transactor)
    val plantLock      = ExclusiveLock.make()
    val thumbnails     = ImagePhotoThumbnailGenerator.make(config.photo.maxThumbnailSize)

    PhotoWriteReconciler.make(using photos, photoFiles, journal).reconcile().discard

    given plantsMetrics: PlantManagerMetricsApi = PrometheusPlantManagerMetrics.make(registry)
    given OperationLedgerMetricsApi             = PrometheusOperationLedgerMetrics.make(registry, plantsMetrics.incrementSubstrateComponent)
    given PlantAttentionMonitorMetricsApi       = PrometheusPlantAttentionMonitorMetrics.make(registry)
    given SubstrateCatalogMetricsApi            = PrometheusSubstrateCatalogMetrics.make(registry)
    given PesticideCatalogMetricsApi            = PrometheusPesticideCatalogMetrics.make(registry)

    val attention = PlantAttentionMonitor.make(config.attention.watering)(using plantStore, dormancyStore, SystemClock) match
      case StartAttentionResult.Started(monitor)   => monitor
      case StartAttentionResult.StartFailed(cause) => throw cause // scalafix:ok DisableSyntax.throw
    forkDiscard:
      val interval = config.attention.recomputeInterval
      repeat(Schedule.fixedInterval(interval).withInitialDelay(interval)):
        attention.refreshAll().discard
    val substrateCatalog = SubstrateCatalog.make(using substrateStore, UuidIdGenerator)
    val pesticideCatalog = PesticideCatalog.make(using pesticideStore, UuidIdGenerator)
    val plants           =
      PlantManager.make(using
        plantStore,
        dormancyStore,
        substrateCatalog,
        UuidIdGenerator,
        SystemClock,
        plantLock,
        () => attention.refreshAll().discard
      )
    plants.list(PlantStatus.Active).discard
    plants.list(PlantStatus.Archived).discard
    Programs(
      plants,
      PhotoManager.make(using photos, photoFiles, journal, thumbnails, UuidIdGenerator, SystemClock),
      OperationLedger.make(using operationStore, plantStore, substrateCatalog, pesticideCatalog, UuidIdGenerator, plantLock),
      attention,
      substrateCatalog.tap(_.getSubstrateComponents.discard),
      pesticideCatalog.tap(_.list.discard)
    )
// $COVERAGE-ON$
