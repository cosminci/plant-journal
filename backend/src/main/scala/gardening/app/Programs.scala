package gardening.app

import gardening.adapters.file.FilePhotoContentStore
import gardening.adapters.image.ImagePhotoThumbnailGenerator
import gardening.adapters.prometheus.*
import gardening.adapters.sqlite.SqliteDormancyStore
import gardening.adapters.sqlite.SqliteOperationStore
import gardening.adapters.sqlite.SqlitePesticideStore
import gardening.adapters.sqlite.SqlitePhotoStore
import gardening.adapters.sqlite.SqlitePhotoWriteJournal
import gardening.adapters.sqlite.SqlitePlantStore
import gardening.adapters.sqlite.SqliteSubstrateStore
import gardening.adapters.system.SystemClock
import gardening.adapters.system.UuidIdGenerator
import gardening.capabilities.ExclusiveLock
import gardening.capabilities.Logger
import gardening.domain.plants.PlantStatus
import gardening.ports.OperationLedgerMetricsApi
import gardening.ports.PesticideCatalogMetricsApi
import gardening.ports.PlantAttentionMonitorMetricsApi
import gardening.ports.PlantManagerMetricsApi
import gardening.ports.SubstrateCatalogMetricsApi
import gardening.usecases.OperationLedger
import gardening.usecases.PesticideCatalog
import gardening.usecases.PhotoManager
import gardening.usecases.PhotoWriteReconciler
import gardening.usecases.PlantAttentionMonitor
import gardening.usecases.PlantAttentionMonitor.StartAttentionResult
import gardening.usecases.PlantManager
import gardening.usecases.SubstrateCatalog
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.Ox
import ox.discard
import ox.forkDiscard
import ox.sleep

import scala.util.chaining.scalaUtilChainingOps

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
      val refreshes = Iterator.continually:
        sleep(config.attention.recomputeInterval)
        attention.refreshAll().discard
      refreshes.foreach(identity)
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
